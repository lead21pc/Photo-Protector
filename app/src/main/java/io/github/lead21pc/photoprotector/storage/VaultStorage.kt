package io.github.lead21pc.photoprotector.storage

import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Low-level vault storage manager.
 *
 * - [stageCopy] runs without holding the coordinator lock so slow external providers do not stall UI/vault checks.
 * - [commitStaged] must be called under the coordinator mutex.
 * - [cleanupTempFilesOnly] NEVER deletes `.vault` or `.meta.json` files.
 */
class VaultStorage(
    val directory: File,
    private val syncDirectory: (File) -> Unit
) {
    enum class VaultIntegrity { VERIFIED, MISSING, CORRUPT, UNAVAILABLE }

    enum class QuickCheckStatus { OK, MISSING, CHANGED, UNAVAILABLE }

    data class StagedCopy(
        val operationId: UUID,
        val tempFile: File,
        val sha256: String,
        val sizeBytes: Long,
        val detectedMimeType: String
    )

    /**
     * [sha256] and [sizeBytes] are the values recorded at protect time when a sidecar exists.
     * [matchesRecord] is false when the bytes on disk no longer match them, i.e. the copy is damaged.
     */
    data class RecoveredVaultEntry(
        val vaultFileName: String,
        val sha256: String,
        val sizeBytes: Long,
        val matchesRecord: Boolean,
        val lastModified: Long,
        val sidecar: VaultSidecar?,
        val detectedMimeType: String
    )

    fun vaultFileNameFor(operationId: UUID): String = "copy-$operationId.vault"

    fun sidecarFileNameFor(vaultFileName: String): String =
        vaultFileName.removeSuffix(".vault") + ".meta.json"

    fun resolveVaultFile(vaultFileName: String): File? {
        if (!VAULT_FILE_REGEX.matches(vaultFileName)) return null
        return try {
            val candidate = File(directory, vaultFileName).canonicalFile
            if (candidate.parentFile == directory.canonicalFile) candidate else null
        } catch (_: IOException) {
            null
        }
    }

    /**
     * Streams [openSource] once into a staging `.part` file, hashes SHA-256, detects MIME from header bytes,
     * fsyncs the file descriptor, and verifies the staged copy before returning.
     */
    suspend fun stageCopy(
        operationId: UUID,
        fallbackMimeType: String? = null,
        openSource: () -> InputStream
    ): StagedCopy {
        ensureDirectoryReady()
        val tempFile = File(directory, "copy-$operationId.part")
        withContext(NonCancellable) {
            Files.deleteIfExists(tempFile.toPath())
        }

        val header = ByteArray(64)
        var headerLen = 0
        var copiedBytes = 0L

        try {
            currentCoroutineContext().ensureActive()
            val digest = MessageDigest.getInstance("SHA-256")
            openSource().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        var count = input.read(buffer)
                        if (count == -1) break
                        if (count == 0) {
                            val singleByte = input.read()
                            if (singleByte == -1) break
                            buffer[0] = singleByte.toByte()
                            count = 1
                        }
                        if (headerLen < header.size) {
                            val toCopy = minOf(count, header.size - headerLen)
                            System.arraycopy(buffer, 0, header, headerLen, toCopy)
                            headerLen += toCopy
                        }
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        copiedBytes += count
                    }
                    if (copiedBytes == 0L) throw EmptyPhotoException()
                    currentCoroutineContext().ensureActive()
                    output.fd.sync()
                }
            }

            val expectedHash = digest.digest().toHex()
            val verifiedHash = computeSha256(tempFile)
            if (verifiedHash != expectedHash) {
                throw VaultIntegrityException()
            }

            val detectedMime = MimeDetector.detect(header, headerLen, fallbackMimeType)
            return StagedCopy(
                operationId = operationId,
                tempFile = tempFile,
                sha256 = expectedHash,
                sizeBytes = copiedBytes,
                detectedMimeType = detectedMime
            )
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try {
                    Files.deleteIfExists(tempFile.toPath())
                } catch (cleanupFailure: Exception) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            throw failure
        }
    }

    /**
     * Atomically promotes [staged] `.part` and writes its [sidecar] `.meta.json`.
     * Caller MUST hold the coordinator mutex.
     */
    suspend fun commitStaged(staged: StagedCopy, sidecar: VaultSidecar): File {
        ensureDirectoryReady()
        val targetVaultFile = resolveVaultFile(sidecar.vaultFileName)
            ?: throw VaultIntegrityException()
        val metaTempFile = File(directory, "copy-${staged.operationId}.meta.part")
        val metaTargetFile = File(directory, sidecarFileNameFor(sidecar.vaultFileName))

        if (targetVaultFile.exists()) {
            throw IOException("Vault destination already exists: ${targetVaultFile.name}")
        }

        try {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                writeAndSync(metaTempFile, sidecar)
                moveSafely(staged.tempFile, targetVaultFile)
                moveSafely(metaTempFile, metaTargetFile)
                syncDirectory(directory)
            }
            return targetVaultFile
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                try {
                    Files.deleteIfExists(metaTempFile.toPath())
                } catch (e: Exception) {
                    failure.addSuppressed(e)
                }
                try {
                    Files.deleteIfExists(staged.tempFile.toPath())
                } catch (e: Exception) {
                    failure.addSuppressed(e)
                }
            }
            throw failure
        }
    }

    /** Caller MUST hold the coordinator mutex. Never replaces an existing sidecar. */
    suspend fun writeSidecarIfMissing(sidecar: VaultSidecar) {
        val target = File(directory, sidecarFileNameFor(sidecar.vaultFileName))
        if (target.exists()) return
        val temp = File(directory, sidecar.vaultFileName.removeSuffix(".vault") + ".meta.part")
        withContext(NonCancellable) {
            writeAndSync(temp, sidecar)
            moveSafely(temp, target)
            syncDirectory(directory)
        }
    }

    private fun writeAndSync(target: File, sidecar: VaultSidecar) {
        FileOutputStream(target).use { out ->
            out.write(sidecar.toJson().toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
    }

    fun quickCheck(
        vaultFileName: String,
        expectedSize: Long,
        expectedLastModified: Long
    ): QuickCheckStatus {
        val file = resolveVaultFile(vaultFileName) ?: return QuickCheckStatus.UNAVAILABLE
        return try {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            when {
                !attrs.isRegularFile -> QuickCheckStatus.UNAVAILABLE
                attrs.size() <= 0L -> QuickCheckStatus.CHANGED
                attrs.size() != expectedSize -> QuickCheckStatus.CHANGED
                attrs.lastModifiedTime().toMillis() != expectedLastModified -> QuickCheckStatus.CHANGED
                else -> QuickCheckStatus.OK
            }
        } catch (_: NoSuchFileException) {
            QuickCheckStatus.MISSING
        } catch (_: FileNotFoundException) {
            if (Files.notExists(file.toPath())) QuickCheckStatus.MISSING else QuickCheckStatus.UNAVAILABLE
        } catch (_: IOException) {
            QuickCheckStatus.UNAVAILABLE
        } catch (_: SecurityException) {
            QuickCheckStatus.UNAVAILABLE
        } catch (_: InvalidPathException) {
            QuickCheckStatus.UNAVAILABLE
        }
    }

    suspend fun deepVerify(vaultFileName: String, expectedSha256: String): VaultIntegrity {
        currentCoroutineContext().ensureActive()
        val file = resolveVaultFile(vaultFileName) ?: return VaultIntegrity.UNAVAILABLE
        return try {
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
            when {
                !attrs.isRegularFile -> VaultIntegrity.UNAVAILABLE
                attrs.size() == 0L -> VaultIntegrity.CORRUPT
                computeSha256(file) == expectedSha256 -> VaultIntegrity.VERIFIED
                else -> VaultIntegrity.CORRUPT
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: NoSuchFileException) {
            VaultIntegrity.MISSING
        } catch (_: FileNotFoundException) {
            if (Files.notExists(file.toPath())) VaultIntegrity.MISSING else VaultIntegrity.UNAVAILABLE
        } catch (_: IOException) {
            VaultIntegrity.UNAVAILABLE
        } catch (_: SecurityException) {
            VaultIntegrity.UNAVAILABLE
        } catch (_: InvalidPathException) {
            VaultIntegrity.UNAVAILABLE
        }
    }

    /**
     * Explicitly removes a vault copy and its sidecar metadata upon user request.
     * Caller MUST hold the coordinator mutex.
     */
    fun deleteVaultEntry(vaultFileName: String): Boolean {
        val vaultFile = resolveVaultFile(vaultFileName) ?: return false
        val sidecarFile = File(directory, sidecarFileNameFor(vaultFile.name))
        val sidecarDeleted = Files.deleteIfExists(sidecarFile.toPath())
        val vaultDeleted = Files.deleteIfExists(vaultFile.toPath())
        if (sidecarDeleted || vaultDeleted) {
            if (directory.exists()) {
                syncDirectory(directory)
            }
        }
        return vaultDeleted || !vaultFile.exists()
    }

    /**
     * Deletes ONLY unreferenced `.part` / `.meta.part` staging files.
     * NEVER deletes `.vault` or `.meta.json` files regardless of DB state.
     */
    fun cleanupTempFilesOnly(activeOperationIds: Set<UUID>): Int {
        if (!directory.exists()) return 0
        val files = directory.listFiles() ?: throw IOException("Cannot list vault directory")
        var removed = 0
        for (file in files) {
            if (!file.isFile) continue
            val match = TEMP_FILE_REGEX.matchEntire(file.name) ?: continue
            val opId = runCatching { UUID.fromString(match.groupValues[1]) }.getOrNull() ?: continue
            if (opId !in activeOperationIds) {
                if (Files.deleteIfExists(file.toPath())) {
                    removed++
                }
            }
        }
        if (removed > 0) {
            syncDirectory(directory)
        }
        return removed
    }

    /**
     * Scans for valid `.vault` files not currently indexed in [referencedNames].
     * Used to rebuild the Room index if the database was corrupted, wiped, or missed a commit.
     */
    suspend fun discoverUnindexedVaultFiles(referencedNames: Set<String>): List<RecoveredVaultEntry> {
        if (!directory.exists()) return emptyList()
        val files = directory.listFiles() ?: throw IOException("Cannot list vault directory")
        val recovered = mutableListOf<RecoveredVaultEntry>()

        for (file in files) {
            currentCoroutineContext().ensureActive()
            if (!file.isFile || !VAULT_FILE_REGEX.matches(file.name)) continue
            if (file.name in referencedNames) continue

            try {
                readUnindexedVaultFile(file)?.let { recovered += it }
            } catch (_: IOException) {
                // One unreadable file must not block recovery of the others. It stays on disk
                // unindexed, so the next startup tries it again.
                continue
            }
        }
        return recovered
    }

    private suspend fun readUnindexedVaultFile(file: File): RecoveredVaultEntry? {
        val sizeBytes = file.length()
        if (sizeBytes <= 0L) return null

        val header = ByteArray(64)
        var headerLen = 0
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count == -1) break
                if (headerLen < header.size) {
                    val toCopy = minOf(count, header.size - headerLen)
                    System.arraycopy(buffer, 0, header, headerLen, toCopy)
                    headerLen += toCopy
                }
                digest.update(buffer, 0, count)
            }
        }
        val actualHash = digest.digest().toHex()
        val detectedMime = MimeDetector.detect(header, headerLen)
        val sidecarFile = File(directory, sidecarFileNameFor(file.name))
        val parsedSidecar = if (sidecarFile.isFile) {
            runCatching { VaultSidecar.fromJson(sidecarFile.readText(Charsets.UTF_8)) }.getOrNull()
                ?.takeIf { it.vaultFileName == file.name }
        } else {
            null
        }

        // Never adopt the hash of damaged bytes as the new reference: that would certify the damage.
        return RecoveredVaultEntry(
            vaultFileName = file.name,
            sha256 = parsedSidecar?.sha256 ?: actualHash,
            sizeBytes = parsedSidecar?.sizeBytes ?: sizeBytes,
            matchesRecord = parsedSidecar == null ||
                (parsedSidecar.sha256 == actualHash && parsedSidecar.sizeBytes == sizeBytes),
            lastModified = file.lastModified(),
            sidecar = parsedSidecar,
            detectedMimeType = parsedSidecar?.mimeType ?: detectedMime
        )
    }

    suspend fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    private fun ensureDirectoryReady() {
        val existed = directory.isDirectory
        if (!existed) {
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Cannot create vault directory")
            }
            val parent = directory.parentFile ?: throw IOException("Vault directory has no parent")
            syncDirectory(parent)
        }
    }

    private fun moveSafely(source: File, target: File) {
        if (target.exists()) {
            throw IOException("Refusing to overwrite existing vault file: ${target.name}")
        }
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath())
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        private val VAULT_FILE_REGEX = Regex("^copy-$UUID_PATTERN\\.vault$")
        private val TEMP_FILE_REGEX = Regex("^copy-($UUID_PATTERN)\\.(part|meta\\.part)$")
    }
}

class EmptyPhotoException : IOException("Source photo is empty")
class VaultIntegrityException : IOException("Vault integrity check failed")
