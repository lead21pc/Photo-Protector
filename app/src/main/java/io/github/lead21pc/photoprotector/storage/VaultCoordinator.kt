package io.github.lead21pc.photoprotector.storage

import io.github.lead21pc.photoprotector.data.PhotoDao
import io.github.lead21pc.photoprotector.data.ProtectedPhotoEntity
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Single owner of vault concurrency and DB/filesystem synchronization.
 * Provider I/O ([VaultStorage.stageCopy]) runs OUTSIDE the mutex; only fast local atomic promotion
 * and Room inserts hold the lock.
 */
class VaultCoordinator(
    val storage: VaultStorage,
    private val dao: PhotoDao,
    private val rebuildMarkerFile: File
) {
    private val mutex = Mutex()
    private val activeOperations = mutableSetOf<UUID>()

    data class ProtectOutcome(
        val photoId: Long,
        val alreadyProtected: Boolean
    )

    data class RecoverySummary(
        val recoveredCount: Int,
        val tempFilesCleaned: Int,
        val triggeredByCorruption: Boolean
    )

    suspend fun protectFromSource(
        operationId: UUID,
        originalUri: String,
        displayName: String,
        resolverMimeType: String?,
        openSource: () -> InputStream
    ): ProtectOutcome {
        val vaultFileName = storage.vaultFileNameFor(operationId)
        val cleanName = VaultSidecar.sanitizeDisplayName(displayName)

        // 1. Fast idempotency & duplicate pre-check before touching provider streams.
        val (alreadyForOp, candidateDuplicates) = mutex.withLock {
            val opRow = dao.findByVaultFileName(vaultFileName)
            val dupRows = if (opRow == null) dao.findByOriginalUri(originalUri) else emptyList()
            if (opRow == null) {
                activeOperations.add(operationId)
            }
            opRow to dupRows
        }

        if (alreadyForOp != null) {
            if (alreadyForOp.originalUri != originalUri ||
                storage.deepVerify(vaultFileName, alreadyForOp.sha256) != VaultStorage.VaultIntegrity.VERIFIED
            ) {
                throw VaultIntegrityException()
            }
            return ProtectOutcome(alreadyForOp.id, alreadyProtected = false)
        }

        try {
            // Check existing healthy copies outside the mutex (deepVerify reads immutable files).
            for (existing in candidateDuplicates) {
                if (storage.deepVerify(existing.vaultFileName, existing.sha256) == VaultStorage.VaultIntegrity.VERIFIED) {
                    return ProtectOutcome(existing.id, alreadyProtected = true)
                }
            }
            if (candidateDuplicates.isNotEmpty()) {
                // Existing row for this URI has a missing/corrupt backup; refuse to silently mask it.
                throw VaultIntegrityException()
            }

            // 2. Stage copy & hash OUTSIDE the mutex so slow providers cannot block reads/checks.
            val staged = storage.stageCopy(operationId, resolverMimeType, openSource)
            try {
                // 3. Hold mutex only for duplicate re-check, atomic move, and Room insert.
                return mutex.withLock {
                    val retryRow = dao.findByVaultFileName(vaultFileName)
                    if (retryRow != null) {
                        if (retryRow.originalUri != originalUri ||
                            storage.deepVerify(vaultFileName, retryRow.sha256) != VaultStorage.VaultIntegrity.VERIFIED
                        ) {
                            throw VaultIntegrityException()
                        }
                        return@withLock ProtectOutcome(retryRow.id, alreadyProtected = false)
                    }

                    // Re-adopt if an earlier run atomically moved the .vault file just before Room committed.
                    val existingTarget = storage.resolveVaultFile(vaultFileName)
                    if (existingTarget != null && existingTarget.isFile) {
                        val existingHash = storage.computeSha256(existingTarget)
                        if (existingHash != staged.sha256) {
                            throw VaultIntegrityException()
                        }
                        val now = System.currentTimeMillis()
                        val adoptedId = withContext(NonCancellable) {
                            dao.insert(
                                ProtectedPhotoEntity(
                                    vaultFileName = vaultFileName,
                                    displayName = cleanName,
                                    mimeType = staged.detectedMimeType,
                                    sha256 = existingHash,
                                    sizeBytes = existingTarget.length(),
                                    vaultLastModified = existingTarget.lastModified(),
                                    originalUri = originalUri,
                                    createdAt = now,
                                    lastVerifiedAt = now
                                )
                            )
                        }
                        return@withLock ProtectOutcome(adoptedId, alreadyProtected = false)
                    }

                    // Re-check originalUri under lock in case another worker committed while we staged.
                    val lockedDuplicates = dao.findByOriginalUri(originalUri)
                    for (existing in lockedDuplicates) {
                        if (storage.deepVerify(existing.vaultFileName, existing.sha256) == VaultStorage.VaultIntegrity.VERIFIED) {
                            return@withLock ProtectOutcome(existing.id, alreadyProtected = true)
                        }
                    }
                    if (lockedDuplicates.isNotEmpty()) {
                        throw VaultIntegrityException()
                    }

                    val now = System.currentTimeMillis()
                    val sidecar = VaultSidecar(
                        vaultFileName = vaultFileName,
                        displayName = cleanName,
                        mimeType = staged.detectedMimeType,
                        sha256 = staged.sha256,
                        sizeBytes = staged.sizeBytes,
                        originalUri = originalUri,
                        createdAt = now
                    )
                    val committedFile = storage.commitStaged(staged, sidecar)
                    val insertedId = withContext(NonCancellable) {
                        dao.insert(
                            ProtectedPhotoEntity(
                                vaultFileName = vaultFileName,
                                displayName = cleanName,
                                mimeType = staged.detectedMimeType,
                                sha256 = staged.sha256,
                                sizeBytes = staged.sizeBytes,
                                vaultLastModified = committedFile.lastModified(),
                                originalUri = originalUri,
                                createdAt = now,
                                lastVerifiedAt = now
                            )
                        )
                    }
                    ProtectOutcome(insertedId, alreadyProtected = false)
                }
            } finally {
                withContext(NonCancellable) {
                    staged.tempFile.delete()
                }
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    activeOperations.remove(operationId)
                }
            }
        }
    }

    suspend fun startupMaintenance(): RecoverySummary {
        val triggeredByCorruption = rebuildMarkerFile.exists()
        val tempCleaned = mutex.withLock {
            storage.cleanupTempFilesOnly(activeOperations.toSet())
        }
        val currentRefs = dao.allVaultFileNames().toSet()
        val unindexed = storage.discoverUnindexedVaultFiles(currentRefs)
        var recovered = 0

        if (unindexed.isNotEmpty()) {
            mutex.withLock {
                val refreshedRefs = dao.allVaultFileNames().toSet()
                val now = System.currentTimeMillis()
                for (entry in unindexed) {
                    if (entry.vaultFileName in refreshedRefs) continue
                    val sidecar = entry.sidecar
                    val entity = ProtectedPhotoEntity(
                        vaultFileName = entry.vaultFileName,
                        displayName = sidecar?.displayName ?: entry.vaultFileName.removeSuffix(".vault"),
                        mimeType = sidecar?.mimeType ?: entry.detectedMimeType,
                        sha256 = entry.sha256,
                        sizeBytes = entry.sizeBytes,
                        vaultLastModified = entry.lastModified,
                        originalUri = sidecar?.originalUri ?: "",
                        createdAt = sidecar?.createdAt ?: entry.lastModified.takeIf { it > 0L } ?: now,
                        lastVerifiedAt = now
                    )
                    val rowId = withContext(NonCancellable) {
                        dao.insertIgnore(entity)
                    }
                    if (rowId > 0L) recovered++
                }
            }
        }

        if (triggeredByCorruption) {
            runCatching { rebuildMarkerFile.delete() }
        }
        return RecoverySummary(
            recoveredCount = recovered,
            tempFilesCleaned = tempCleaned,
            triggeredByCorruption = triggeredByCorruption
        )
    }

    fun quickCheck(photo: ProtectedPhotoEntity): VaultStorage.QuickCheckStatus =
        storage.quickCheck(photo.vaultFileName, photo.sizeBytes, photo.vaultLastModified)

    suspend fun deepVerifyAndRecord(photo: ProtectedPhotoEntity): VaultStorage.VaultIntegrity {
        val result = storage.deepVerify(photo.vaultFileName, photo.sha256)
        if (result == VaultStorage.VaultIntegrity.VERIFIED) {
            val file = storage.resolveVaultFile(photo.vaultFileName)
            val modified = file?.lastModified() ?: photo.vaultLastModified
            dao.updateVerification(photo.id, System.currentTimeMillis(), modified)
        }
        return result
    }

    suspend fun deleteProtectedPhoto(photoId: Long): Boolean = mutex.withLock {
        val entity = dao.findById(photoId) ?: return@withLock false
        withContext(NonCancellable) {
            storage.deleteVaultEntry(entity.vaultFileName)
            dao.deleteById(photoId) > 0
        }
    }
}
