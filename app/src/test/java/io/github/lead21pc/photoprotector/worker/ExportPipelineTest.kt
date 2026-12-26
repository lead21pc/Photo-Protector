package io.github.lead21pc.photoprotector.worker

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.lead21pc.photoprotector.data.ProtectedPhotosDatabase
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExportPipelineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: ProtectedPhotosDatabase
    private lateinit var storage: VaultStorage
    private lateinit var coordinator: VaultCoordinator

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ProtectedPhotosDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        storage = VaultStorage(tempFolder.newFolder("vault")) { }
        coordinator = VaultCoordinator(storage, db.photoDao(), File(tempFolder.root, "marker"))
        FakeFolderProvider.install(tempFolder.newFolder("sdcard"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun jpeg(marker: Int) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), marker.toByte())

    private suspend fun protect(name: String, bytes: ByteArray): Long = coordinator.protectFromSource(
        operationId = UUID.randomUUID(),
        originalUri = "content://test/${UUID.randomUUID()}",
        displayName = name,
        resolverMimeType = "image/jpeg"
    ) { ByteArrayInputStream(bytes) }.photoId

    private suspend fun vaultFileOf(photoId: Long): File =
        storage.resolveVaultFile(db.photoDao().findById(photoId)!!.vaultFileName)!!

    private suspend fun export(workId: UUID = UUID.randomUUID()): ListenableWorker.Result =
        TestListenableWorkerBuilder<ExportVaultWorker>(context)
            .setId(workId)
            .setInputData(ExportVaultWorker.inputData(FakeFolderProvider.treeUri))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker = ExportVaultWorker(appContext, workerParameters, db.photoDao(), coordinator)
            })
            .build()
            .doWork()

    private fun ListenableWorker.Result.errorCode() =
        (this as ListenableWorker.Result.Failure).outputData.getString(ExportVaultWorker.KEY_ERROR_CODE)

    private fun exportFolders() = FakeFolderProvider.root.listFiles()!!.toList()

    private fun exportedFiles(): Map<String, ByteArray> =
        exportFolders().single().listFiles()!!.associate { it.name to it.readBytes() }

    private fun assertChecksumsMatch(files: Map<String, ByteArray>) {
        val listed = files.getValue(ExportVaultWorker.CHECKSUM_FILE_NAME).decodeToString().trimEnd().lines()
            .associate { line -> line.substringAfter("  ") to line.substringBefore("  ") }
        val actual = (files - ExportVaultWorker.CHECKSUM_FILE_NAME).mapValues { (_, bytes) ->
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
        assertEquals(actual, listed)
    }

    @Test
    fun exportsOrdinaryFilesWithUniqueNamesAndChecksums() = runTest {
        protect("trip.jpg", jpeg(1))
        protect("TRIP.jpg", jpeg(2))
        protect("a:b.jpg", jpeg(3))

        val result = export()

        assertTrue("Got $result", result is ListenableWorker.Result.Success)
        assertEquals(3, result.outputData.getInt(ExportVaultWorker.KEY_EXPORTED, 0))
        assertEquals(exportFolders().single().name, result.outputData.getString(ExportVaultWorker.KEY_FOLDER_NAME))
        val files = exportedFiles()
        assertEquals(4, files.size)
        assertEquals(4, files.keys.map { it.lowercase() }.toSet().size)
        // The checksum list must use the name the provider chose, not the one that was requested.
        assertArrayEquals(jpeg(3), files["a_b.jpg"])
        assertChecksumsMatch(files)
        assertEquals("The vault must be untouched", 3, db.photoDao().getAll().size)
    }

    @Test
    fun damagedAndMissingCopiesAreSkippedAndCounted() = runTest {
        protect("good.jpg", jpeg(1))
        vaultFileOf(protect("damaged.jpg", jpeg(2))).writeBytes(jpeg(9))
        assertTrue(vaultFileOf(protect("missing.jpg", jpeg(3))).delete())

        // One grant besides the folder's: releasing it while iterating a live list used to throw.
        val photoGrant = Uri.parse("content://test/photo")
        context.contentResolver.takePersistableUriPermission(photoGrant, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.contentResolver.takePersistableUriPermission(
            FakeFolderProvider.treeUri,
            ExportVaultWorker.FOLDER_GRANT_FLAGS
        )

        val result = export()

        assertEquals(listOf(photoGrant), context.contentResolver.persistedUriPermissions.map { it.uri })
        assertEquals(1, result.outputData.getInt(ExportVaultWorker.KEY_EXPORTED, 0))
        assertEquals(2, result.outputData.getInt(ExportVaultWorker.KEY_SKIPPED, 0))
        assertEquals(setOf("good.jpg", ExportVaultWorker.CHECKSUM_FILE_NAME), exportedFiles().keys)
    }

    @Test
    fun nothingIntactLeavesNoFolderBehind() = runTest {
        vaultFileOf(protect("damaged.jpg", jpeg(2))).writeBytes(jpeg(9))

        assertEquals("NOTHING_TO_EXPORT", export().errorCode())
        assertTrue(exportFolders().isEmpty())
    }

    @Test
    fun retryResumesInSameFolderWithoutDuplicatesOrPartialFiles() = runTest {
        repeat(3) { protect("p$it.jpg", jpeg(it)) }
        val written = mutableListOf<String>()
        FakeFolderProvider.onWrite = { file ->
            if (written.size == 1) {
                written += "failed"
                throw FileNotFoundException("USB drive unplugged")
            }
            written += file.name
        }
        val workId = UUID.randomUUID()

        assertEquals(ListenableWorker.Result.retry(), export(workId))
        assertEquals("Partial file must be removed", 1, exportedFiles().size)
        val result = export(workId)

        assertEquals(3, result.outputData.getInt(ExportVaultWorker.KEY_EXPORTED, 0))
        assertEquals("Each photo is written once", 3, written.count { it.startsWith("p") })
        assertEquals(4, exportedFiles().size)
        assertChecksumsMatch(exportedFiles())
    }

    @Test
    fun fileLeftHalfWrittenByKilledProcessIsReplaced() = runTest {
        protect("photo.jpg", jpeg(1))
        val workId = UUID.randomUUID()
        val folder = File(FakeFolderProvider.root, "earlier").apply { mkdir() }
        File(folder, "photo.jpg").writeBytes(byteArrayOf(0xFF.toByte()))
        fun documentUri(path: String): Uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(
            FakeFolderProvider.treeUri,
            "${FakeFolderProvider.root.name}/$path"
        )
        ExportJournal.forWork(context, workId).apply {
            recordFolder(documentUri("earlier"))
            recordStart(documentUri("earlier/photo.jpg"))
        }

        assertTrue(export(workId) is ListenableWorker.Result.Success)
        assertArrayEquals(jpeg(1), exportedFiles()["photo.jpg"])
    }

    @Test
    fun destinationThatAltersDataIsNeverReportedAsExported() = runTest {
        protect("photo.jpg", jpeg(1))
        FakeFolderProvider.corruptWrites = true
        val workId = UUID.randomUUID()

        assertEquals(ListenableWorker.Result.retry(), export(workId))
        assertEquals(ListenableWorker.Result.retry(), export(workId))
        val result = export(workId)

        assertEquals("DESTINATION_ERROR", result.errorCode())
        assertEquals(0, result.outputData.getInt(ExportVaultWorker.KEY_EXPORTED, -1))
        assertTrue(exportedFiles().isEmpty())
    }

    @Test
    fun revokedFolderAccessFailsWithoutRetrying() = runTest {
        protect("photo.jpg", jpeg(1))
        FakeFolderProvider.denyAccess = true

        assertEquals("ACCESS_DENIED", export().errorCode())
    }

    @Test
    fun journalIgnoresRecordCutShortByCrash() {
        val file = File(tempFolder.root, "journal.tsv")
        ExportJournal(file).recordDone(7, ExportJournal.ExportedFile("a.jpg", "abc"))
        file.appendText("done\t8\tde")

        val journal = ExportJournal(file)

        assertEquals(setOf(7L), journal.exported.keys)
        assertFalse(8L in journal.exported)
    }
}
