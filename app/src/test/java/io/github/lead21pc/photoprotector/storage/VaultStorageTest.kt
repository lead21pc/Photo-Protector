package io.github.lead21pc.photoprotector.storage

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class VaultStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createStorage(): Pair<VaultStorage, File> {
        val root = tempFolder.newFolder("app_files")
        val vaultDir = File(root, "protected_vault")
        return VaultStorage(vaultDir) { /* no-op dir fsync on JVM */ } to vaultDir
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun stageAndCommitCopiesOnceDetectsPngAndWritesValidSidecar() = runTest {
        val (storage, vaultDir) = createStorage()
        val pngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
        )
        val opId = UUID.randomUUID()
        var openCount = 0

        val staged = storage.stageCopy(opId, "application/octet-stream") {
            openCount++
            ByteArrayInputStream(pngBytes)
        }

        assertEquals(1, openCount)
        assertEquals("image/png", staged.detectedMimeType)
        assertEquals(sha256Hex(pngBytes), staged.sha256)
        assertEquals(pngBytes.size.toLong(), staged.sizeBytes)
        assertTrue(staged.tempFile.exists())

        val vaultFileName = storage.vaultFileNameFor(opId)
        val sidecar = VaultSidecar(
            vaultFileName = vaultFileName,
            displayName = "test.png",
            mimeType = staged.detectedMimeType,
            sha256 = staged.sha256,
            sizeBytes = staged.sizeBytes,
            originalUri = "content://media/external/images/media/42",
            createdAt = 123456789L
        )
        val committed = storage.commitStaged(staged, sidecar)

        assertTrue(committed.isFile)
        assertEquals(vaultFileName, committed.name)
        assertTrue(pngBytes.contentEquals(committed.readBytes()))
        assertTrue(!staged.tempFile.exists())

        val sidecarFile = File(vaultDir, storage.sidecarFileNameFor(vaultFileName))
        assertTrue(sidecarFile.isFile)
        val parsed = VaultSidecar.fromJson(sidecarFile.readText(Charsets.UTF_8))
        assertEquals(sidecar, parsed)
    }

    @Test
    fun stageCopyRejectsEmptyStreamAndCleansUpTempFile() = runTest {
        val (storage, vaultDir) = createStorage()
        val opId = UUID.randomUUID()

        var thrown: Throwable? = null
        try {
            storage.stageCopy(opId) { ByteArrayInputStream(ByteArray(0)) }
        } catch (t: Throwable) {
            thrown = t
        }

        assertTrue(thrown is EmptyPhotoException)
        assertEquals(0, vaultDir.listFiles()?.size ?: 0)
    }

    @Test
    fun mimeDetectorRecognizesMajorImageFormats() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII)
        val gif = "GIF89a...".toByteArray(Charsets.US_ASCII)
        val heic = byteArrayOf(0, 0, 0, 0x18) + "ftypheic".toByteArray(Charsets.US_ASCII)
        val avif = byteArrayOf(0, 0, 0, 0x18) + "ftypavif".toByteArray(Charsets.US_ASCII)

        assertEquals("image/jpeg", MimeDetector.detect(jpeg, jpeg.size))
        assertEquals("image/webp", MimeDetector.detect(webp, webp.size))
        assertEquals("image/gif", MimeDetector.detect(gif, gif.size))
        assertEquals("image/heic", MimeDetector.detect(heic, heic.size))
        assertEquals("image/avif", MimeDetector.detect(avif, avif.size))
    }

    @Test
    fun resolveVaultFileRejectsPathTraversalAndNonVaultNames() {
        val (storage, _) = createStorage()
        val validName = storage.vaultFileNameFor(UUID.randomUUID())

        assertNotNull(storage.resolveVaultFile(validName))
        assertNull(storage.resolveVaultFile("../$validName"))
        assertNull(storage.resolveVaultFile("copy-not-a-uuid.vault"))
        assertNull(storage.resolveVaultFile("copy-11111111-1111-1111-1111-111111111111.part"))
    }

    @Test
    fun cleanupTempFilesOnlyNeverDeletesVaultOrSidecarFilesEvenWithoutDbReferences() = runTest {
        val (storage, vaultDir) = createStorage()
        val committedOp = UUID.randomUUID()
        val activeOp = UUID.randomUUID()
        val orphanedOp = UUID.randomUUID()
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

        val staged = storage.stageCopy(committedOp) { ByteArrayInputStream(jpegBytes) }
        val vaultFileName = storage.vaultFileNameFor(committedOp)
        val committed = storage.commitStaged(
            staged,
            VaultSidecar(
                vaultFileName = vaultFileName,
                displayName = "keep.jpg",
                mimeType = "image/jpeg",
                sha256 = staged.sha256,
                sizeBytes = staged.sizeBytes,
                originalUri = "content://test/1",
                createdAt = 1000L
            )
        )

        val activePart = File(vaultDir, "copy-$activeOp.part").apply { writeBytes(byteArrayOf(9)) }
        val orphanedPart = File(vaultDir, "copy-$orphanedOp.part").apply { writeBytes(byteArrayOf(8)) }
        val orphanedMetaPart = File(vaultDir, "copy-$orphanedOp.meta.part").apply { writeText("{}") }

        val removed = storage.cleanupTempFilesOnly(activeOperationIds = setOf(activeOp))

        assertEquals(2, removed)
        assertTrue(committed.exists())
        assertTrue(File(vaultDir, storage.sidecarFileNameFor(vaultFileName)).exists())
        assertTrue(activePart.exists())
        assertTrue(!orphanedPart.exists())
        assertTrue(!orphanedMetaPart.exists())
    }

    @Test
    fun discoverUnindexedVaultFilesHandlesBothValidSidecarAndMissingOrTamperedSidecar() = runTest {
        val (storage, vaultDir) = createStorage()
        val op1 = UUID.randomUUID()
        val op2 = UUID.randomUUID()
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 5, 6, 7)
        val jpgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7)

        val staged1 = storage.stageCopy(op1) { ByteArrayInputStream(pngBytes) }
        storage.commitStaged(
            staged1,
            VaultSidecar(
                vaultFileName = storage.vaultFileNameFor(op1),
                displayName = "family.png",
                mimeType = "image/png",
                sha256 = staged1.sha256,
                sizeBytes = staged1.sizeBytes,
                originalUri = "content://provider/10",
                createdAt = 5555L
            )
        )

        val staged2 = storage.stageCopy(op2) { ByteArrayInputStream(jpgBytes) }
        val name2 = storage.vaultFileNameFor(op2)
        storage.commitStaged(
            staged2,
            VaultSidecar(
                vaultFileName = name2,
                displayName = "holiday.jpg",
                mimeType = "image/jpeg",
                sha256 = staged2.sha256,
                sizeBytes = staged2.sizeBytes,
                originalUri = "content://provider/20",
                createdAt = 6666L
            )
        )
        // Bytes no longer matching the recorded hash must be reported as damaged, not re-certified.
        Files.writeString(
            File(vaultDir, storage.sidecarFileNameFor(name2)).toPath(),
            """{"schemaVersion":1,"vaultFileName":"$name2","displayName":"holiday.jpg","mimeType":"image/jpeg","sha256":"${"0".repeat(64)}","sizeBytes":7,"originalUri":"x","createdAt":1}"""
        )

        // Without any sidecar, the bytes themselves are the only reference left.
        val name3 = storage.vaultFileNameFor(UUID.randomUUID())
        File(vaultDir, name3).writeBytes(jpgBytes)

        val recovered = storage.discoverUnindexedVaultFiles(referencedNames = emptySet())
        assertEquals(3, recovered.size)

        val entry3 = recovered.first { it.vaultFileName == name3 }
        assertNull(entry3.sidecar)
        assertTrue(entry3.matchesRecord)
        assertEquals(sha256Hex(jpgBytes), entry3.sha256)

        val entry1 = recovered.first { it.vaultFileName == storage.vaultFileNameFor(op1) }
        assertNotNull(entry1.sidecar)
        assertTrue(entry1.matchesRecord)
        assertEquals("family.png", entry1.sidecar?.displayName)
        assertEquals("image/png", entry1.detectedMimeType)

        val entry2 = recovered.first { it.vaultFileName == name2 }
        assertFalse(entry2.matchesRecord)
        assertEquals("0".repeat(64), entry2.sha256)
        assertEquals("holiday.jpg", entry2.sidecar?.displayName)
        assertEquals("image/jpeg", entry2.detectedMimeType)
    }

    @Test
    fun oneUnreadableVaultFileDoesNotBlockRecoveryOfOthers() = runTest {
        val (storage, vaultDir) = createStorage()
        vaultDir.mkdirs()
        val names = List(3) { storage.vaultFileNameFor(UUID.randomUUID()) }
        names.forEach { File(vaultDir, it).writeBytes(byteArrayOf(1, 2, 3)) }
        val unreadable = File(vaultDir, names[1]).apply { setReadable(false, false) }
        assumeFalse("File permissions are not enforced for this user (root)", unreadable.canRead())

        val recovered = storage.discoverUnindexedVaultFiles(referencedNames = emptySet())

        assertEquals(setOf(names[0], names[2]), recovered.map { it.vaultFileName }.toSet())
        assertTrue(unreadable.exists())
    }

    @Test
    fun restoredFileNamesKeepRawAndTiffExtensions() {
        assertEquals("DSC1.dng", MimeDetector.ensureFileNameWithExtension("DSC1.dng", "image/x-adobe-dng"))
        assertEquals("scan.tiff", MimeDetector.ensureFileNameWithExtension("scan.tiff", "image/tiff"))
        assertEquals("IMG.CR2", MimeDetector.ensureFileNameWithExtension("IMG.CR2", "image/x-canon-cr2"))
        assertEquals("v1.0.jpg", MimeDetector.ensureFileNameWithExtension("v1.0", "image/jpeg"))
        assertEquals("scan.tif", MimeDetector.ensureFileNameWithExtension("scan", "image/tiff"))
        assertEquals("photo.jpg", MimeDetector.ensureFileNameWithExtension("photo", "image/x-unknown"))
    }

    @Test
    fun quickCheckAndDeepVerifyDetectMissingAndTamperedFiles() = runTest {
        val (storage, _) = createStorage()
        val op = UUID.randomUUID()
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
        val staged = storage.stageCopy(op) { ByteArrayInputStream(bytes) }
        val name = storage.vaultFileNameFor(op)
        val file = storage.commitStaged(
            staged,
            VaultSidecar(
                vaultFileName = name,
                displayName = "pic.png",
                mimeType = "image/png",
                sha256 = staged.sha256,
                sizeBytes = staged.sizeBytes,
                originalUri = "content://test/9",
                createdAt = 1000L
            )
        )

        assertEquals(VaultStorage.QuickCheckStatus.OK, storage.quickCheck(name, file.length(), file.lastModified()))
        assertEquals(VaultStorage.VaultIntegrity.VERIFIED, storage.deepVerify(name, staged.sha256))

        // Corrupt 1 byte while keeping exact file size.
        val modified = file.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 0xFF).toByte() }
        file.writeBytes(modified)
        assertEquals(VaultStorage.VaultIntegrity.CORRUPT, storage.deepVerify(name, staged.sha256))

        file.delete()
        assertEquals(VaultStorage.QuickCheckStatus.MISSING, storage.quickCheck(name, staged.sizeBytes, 0L))
        assertEquals(VaultStorage.VaultIntegrity.MISSING, storage.deepVerify(name, staged.sha256))
    }

    @Test
    fun deleteVaultEntryRemovesVaultAndSidecarWithoutAffectingOtherEntries() = runTest {
        val (storage, vaultDir) = createStorage()
        val opKeep = UUID.randomUUID()
        val opDelete = UUID.randomUUID()
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)

        val s1 = storage.stageCopy(opKeep) { ByteArrayInputStream(bytes) }
        val keepName = storage.vaultFileNameFor(opKeep)
        val keepFile = storage.commitStaged(
            s1,
            VaultSidecar(
                vaultFileName = keepName,
                displayName = "keep.jpg",
                mimeType = "image/jpeg",
                sha256 = s1.sha256,
                sizeBytes = s1.sizeBytes,
                originalUri = "content://test/keep",
                createdAt = 1000L
            )
        )

        val s2 = storage.stageCopy(opDelete) { ByteArrayInputStream(bytes) }
        val deleteName = storage.vaultFileNameFor(opDelete)
        val deleteFile = storage.commitStaged(
            s2,
            VaultSidecar(
                vaultFileName = deleteName,
                displayName = "delete.jpg",
                mimeType = "image/jpeg",
                sha256 = s2.sha256,
                sizeBytes = s2.sizeBytes,
                originalUri = "content://test/delete",
                createdAt = 2000L
            )
        )

        assertTrue(storage.deleteVaultEntry(deleteName))
        assertTrue(!deleteFile.exists())
        assertTrue(!File(vaultDir, storage.sidecarFileNameFor(deleteName)).exists())
        assertTrue(keepFile.exists())
        assertTrue(File(vaultDir, storage.sidecarFileNameFor(keepName)).exists())
        assertTrue(!storage.deleteVaultEntry("../$keepName"))
    }
}
