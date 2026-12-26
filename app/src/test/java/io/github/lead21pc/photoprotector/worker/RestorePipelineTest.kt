package io.github.lead21pc.photoprotector.worker

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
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
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RestorePipelineTest {

    private lateinit var context: Context
    private lateinit var db: ProtectedPhotosDatabase
    private lateinit var storage: VaultStorage
    private lateinit var coordinator: VaultCoordinator
    private lateinit var vaultDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ProtectedPhotosDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vaultDir = File(context.filesDir, "restore_test_${UUID.randomUUID()}")
        val marker = File(context.filesDir, "marker_${UUID.randomUUID()}")
        storage = VaultStorage(vaultDir) { }
        coordinator = VaultCoordinator(storage, db.photoDao(), marker)
        FakeMediaStoreProvider.register(context)
        FakeMediaStoreProvider.reset()
    }

    @After
    fun tearDown() {
        db.close()
        vaultDir.deleteRecursively()
        FakeMediaStoreProvider.reset()
    }

    private fun workerFactory(): WorkerFactory = object : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters
        ): ListenableWorker = RestorePhotoWorker(
            appContext = appContext,
            params = workerParameters,
            dao = db.photoDao(),
            coordinator = coordinator,
            targetCollectionUri = FakeMediaStoreProvider.COLLECTION_URI
        )
    }

    @Test
    fun restoreWritesPendingVerifiesBeforePublishingPreservesVaultAndOriginalUri() = runTest {
        val originalBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5)
        val originalUri = "content://external.provider/images/99"
        val protected = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = originalUri,
            displayName = "family_portrait",
            resolverMimeType = "image/png"
        ) { ByteArrayInputStream(originalBytes) }

        val worker = TestListenableWorkerBuilder<RestorePhotoWorker>(context)
            .setInputData(RestorePhotoWorker.inputData(protected.photoId))
            .setWorkerFactory(workerFactory())
            .build()

        val result = worker.doWork()
        assertTrue(result is ListenableWorker.Result.Success)
        val restoredUri = (result as ListenableWorker.Result.Success).outputData.getString(RestorePhotoWorker.KEY_RESTORED_URI)
        assertNotNull(restoredUri)

        // Check strict ordering: insert(IS_PENDING=1) -> write -> verify read while IS_PENDING=1 -> update(IS_PENDING=0)
        assertEquals(
            listOf("INSERT_PENDING_1", "OPEN_WRITE", "OPEN_READ_WHILE_PENDING_1", "UPDATE_PENDING_0"),
            FakeMediaStoreProvider.events
        )
        assertEquals("family_portrait.png", FakeMediaStoreProvider.lastInsertedDisplayName)
        assertEquals("image/png", FakeMediaStoreProvider.lastInsertedMimeType)
        assertTrue(originalBytes.contentEquals(FakeMediaStoreProvider.storedFile?.readBytes()))

        // Original provenance and vault copy MUST both remain intact.
        val updatedEntity = db.photoDao().findById(protected.photoId)!!
        assertEquals(originalUri, updatedEntity.originalUri)
        assertEquals(restoredUri, updatedEntity.lastRestoredUri)
        assertNotNull(updatedEntity.lastRestoredAt)
        val vaultFile = storage.resolveVaultFile(updatedEntity.vaultFileName)!!
        assertTrue(vaultFile.exists())
        assertTrue(originalBytes.contentEquals(vaultFile.readBytes()))
    }

    @Test
    fun restoreRefusesCorruptOrMissingVaultCopyWithoutTouchingMediaStore() = runTest {
        val originalBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 9, 8, 7, 6)
        val protected = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://external.provider/images/5",
            displayName = "corrupt_test.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(originalBytes) }
        val entity = db.photoDao().findById(protected.photoId)!!
        val vaultFile = storage.resolveVaultFile(entity.vaultFileName)!!

        // Corrupt a byte in the vault file.
        val tampered = vaultFile.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 0xFF).toByte() }
        vaultFile.writeBytes(tampered)

        val corruptWorker = TestListenableWorkerBuilder<RestorePhotoWorker>(context)
            .setInputData(RestorePhotoWorker.inputData(protected.photoId))
            .setWorkerFactory(workerFactory())
            .build()
        val corruptResult = corruptWorker.doWork()
        assertTrue(corruptResult is ListenableWorker.Result.Failure)
        assertEquals("VAULT_INVALID", (corruptResult as ListenableWorker.Result.Failure).outputData.getString(RestorePhotoWorker.KEY_ERROR_CODE))
        assertTrue(FakeMediaStoreProvider.events.isEmpty())

        // Delete the vault file.
        vaultFile.delete()
        val missingWorker = TestListenableWorkerBuilder<RestorePhotoWorker>(context)
            .setInputData(RestorePhotoWorker.inputData(protected.photoId))
            .setWorkerFactory(workerFactory())
            .build()
        val missingResult = missingWorker.doWork()
        assertTrue(missingResult is ListenableWorker.Result.Failure)
        assertEquals("VAULT_INVALID", (missingResult as ListenableWorker.Result.Failure).outputData.getString(RestorePhotoWorker.KEY_ERROR_CODE))
        assertTrue(FakeMediaStoreProvider.events.isEmpty())
    }

    @Test
    fun restoreDeletesPendingEntryAndNeverPublishesIfDestinationHashMismatches() = runTest {
        val originalBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 4, 3, 2, 1)
        val protected = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://external.provider/images/77",
            displayName = "verify_fail.png",
            resolverMimeType = "image/png"
        ) { ByteArrayInputStream(originalBytes) }

        FakeMediaStoreProvider.tamperReadback = true

        val worker = TestListenableWorkerBuilder<RestorePhotoWorker>(context)
            .setInputData(RestorePhotoWorker.inputData(protected.photoId))
            .setWorkerFactory(workerFactory())
            .build()

        val result = worker.doWork()
        assertTrue(
            "Expected Failure but got $result; events=${FakeMediaStoreProvider.events}",
            result is ListenableWorker.Result.Failure
        )
        assertEquals("RESTORE_VERIFY_FAILED", (result as ListenableWorker.Result.Failure).outputData.getString(RestorePhotoWorker.KEY_ERROR_CODE))

        // Must NEVER publish (UPDATE_PENDING_0 must be absent) and MUST clean up pending item.
        assertTrue("UPDATE_PENDING_0" !in FakeMediaStoreProvider.events)
        assertTrue("DELETE_PENDING" in FakeMediaStoreProvider.events)
        assertNull(db.photoDao().findById(protected.photoId)!!.lastRestoredUri)
    }

    private suspend fun protectAndRestore(): Pair<Long, ListenableWorker.Result> {
        val protected = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://external.provider/images/1",
            displayName = "photo.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1)) }
        val worker = TestListenableWorkerBuilder<RestorePhotoWorker>(context)
            .setInputData(RestorePhotoWorker.inputData(protected.photoId))
            .setWorkerFactory(workerFactory())
            .build()
        return protected.photoId to worker.doWork()
    }

    @Test
    fun restoreIsNotReportedAsDoneWhenMediaStoreDoesNotPublish() = runTest {
        FakeMediaStoreProvider.publishedRows = 0

        val (photoId, result) = protectAndRestore()

        assertEquals(ListenableWorker.Result.retry(), result)
        assertTrue("DELETE_PENDING" in FakeMediaStoreProvider.events)
        assertNull(db.photoDao().findById(photoId)!!.lastRestoredUri)
    }

    @Test
    fun publishedRestoreSucceedsEvenIfRecordingItFails() = runTest {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_record BEFORE UPDATE OF lastRestoredUri ON protected_photos " +
                "BEGIN SELECT RAISE(ABORT, 'simulated'); END"
        )

        val (_, result) = protectAndRestore()

        assertTrue("Expected Success but got $result", result is ListenableWorker.Result.Success)
        assertTrue("DELETE_PENDING" !in FakeMediaStoreProvider.events)
    }

    class FakeMediaStoreProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val isPending = values?.getAsInteger(MediaStore.Images.Media.IS_PENDING) ?: -1
            currentIsPending = isPending
            lastInsertedDisplayName = values?.getAsString(MediaStore.Images.Media.DISPLAY_NAME)
            lastInsertedMimeType = values?.getAsString(MediaStore.Images.Media.MIME_TYPE)
            events += "INSERT_PENDING_$isPending"
            storedFile = File.createTempFile("mediastore_sim_", ".bin").apply { deleteOnExit() }
            return Uri.withAppendedPath(COLLECTION_URI, "101")
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            val file = storedFile ?: throw FileNotFoundException("No pending file")
            return if (mode.contains("w")) {
                events += "OPEN_WRITE"
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
                AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            } else {
                events += "OPEN_READ_WHILE_PENDING_$currentIsPending"
                if (tamperReadback) {
                    val badFile = File.createTempFile("mediastore_bad_", ".bin").apply {
                        writeBytes(byteArrayOf(0x00, 0x01, 0x02))
                        deleteOnExit()
                    }
                    val pfd = ParcelFileDescriptor.open(badFile, ParcelFileDescriptor.MODE_READ_ONLY)
                    AssetFileDescriptor(pfd, 0, badFile.length())
                } else {
                    val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    AssetFileDescriptor(pfd, 0, file.length())
                }
            }
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            val pending = values?.getAsInteger(MediaStore.Images.Media.IS_PENDING) ?: -1
            currentIsPending = pending
            events += "UPDATE_PENDING_$pending"
            return publishedRows
        }

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            events += "DELETE_PENDING"
            storedFile?.delete()
            storedFile = null
            return 1
        }

        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun getType(uri: Uri): String? = lastInsertedMimeType

        companion object {
            const val AUTHORITY = "io.github.lead21pc.photoprotector.test.mediastore"
            val COLLECTION_URI: Uri = Uri.parse("content://$AUTHORITY/images")

            val events = mutableListOf<String>()
            var currentIsPending: Int = -1
            var lastInsertedDisplayName: String? = null
            var lastInsertedMimeType: String? = null
            var storedFile: File? = null
            var tamperReadback: Boolean = false
            var publishedRows: Int = 1

            fun register(context: Context) {
                Robolectric.buildContentProvider(FakeMediaStoreProvider::class.java).create(AUTHORITY)
            }

            fun reset() {
                events.clear()
                currentIsPending = -1
                lastInsertedDisplayName = null
                lastInsertedMimeType = null
                storedFile?.delete()
                storedFile = null
                tamperReadback = false
                publishedRows = 1
            }
        }
    }
}
