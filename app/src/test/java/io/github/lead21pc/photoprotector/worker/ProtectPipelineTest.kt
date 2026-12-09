package io.github.lead21pc.photoprotector.worker

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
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
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProtectPipelineTest {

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
        vaultDir = File(context.filesDir, "protect_test_${UUID.randomUUID()}")
        val marker = File(context.filesDir, "marker_${UUID.randomUUID()}")
        storage = VaultStorage(vaultDir) { }
        coordinator = VaultCoordinator(storage, db.photoDao(), marker)
    }

    @After
    fun tearDown() {
        db.close()
        vaultDir.deleteRecursively()
    }

    @Test
    fun sameOperationIdRetryIsIdempotentAndDoesNotDuplicate() = runTest {
        val opId = UUID.randomUUID()
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)

        val first = coordinator.protectFromSource(
            operationId = opId,
            originalUri = "content://test/photo/1",
            displayName = "a.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(bytes) }

        val retry = coordinator.protectFromSource(
            operationId = opId,
            originalUri = "content://test/photo/1",
            displayName = "a.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(bytes) }

        assertEquals(first.photoId, retry.photoId)
        assertFalse(first.alreadyProtected)
        assertEquals(1, db.photoDao().getAll().size)
    }

    @Test
    fun repeatDifferentOperationOnSameUriReusesExistingHealthyCopy() = runTest {
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 5, 6, 7)

        val first = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://test/photo/same",
            displayName = "same.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(bytes) }

        val second = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://test/photo/same",
            displayName = "same.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(bytes) }

        assertEquals(first.photoId, second.photoId)
        assertTrue(second.alreadyProtected)
        assertEquals(1, db.photoDao().getAll().size)
    }

    @Test
    fun slowProviderDuringStageCopyDoesNotBlockOtherQuickChecksOrUnrelatedProtect() = runTest {
        val bytesA = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2)
        val bytesB = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 3, 4)

        val existing = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://test/existing",
            displayName = "existing.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(bytesA) }
        val existingRow = db.photoDao().findById(existing.photoId)!!

        val readStarted = CountDownLatch(1)
        val releaseSlowProvider = CountDownLatch(1)
        val slowStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int {
                readStarted.countDown()
                releaseSlowProvider.await(5, TimeUnit.SECONDS)
                return if (pos < bytesA.size) bytesA[pos++].toInt() and 0xFF else -1
            }
        }

        val slowJob = async(kotlinx.coroutines.Dispatchers.IO) {
            coordinator.protectFromSource(
                operationId = UUID.randomUUID(),
                originalUri = "content://test/slow",
                displayName = "slow.jpg",
                resolverMimeType = "image/jpeg"
            ) { slowStream }
        }

        assertTrue(readStarted.await(2, TimeUnit.SECONDS))

        // While slowJob is blocked in provider stream I/O, both quickCheck AND another Protect MUST complete immediately.
        assertEquals(VaultStorage.QuickCheckStatus.OK, coordinator.quickCheck(existingRow))
        val fastOutcome = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://test/fast",
            displayName = "fast.png",
            resolverMimeType = "image/png"
        ) { ByteArrayInputStream(bytesB) }
        assertTrue(fastOutcome.photoId > 0L)

        releaseSlowProvider.countDown()
        val slowOutcome = slowJob.await()
        assertTrue(slowOutcome.photoId > 0L)
        assertEquals(3, db.photoDao().getAll().size)
    }

    @Test
    fun workerRetriesTransientIoErrorAndFailsPermanentlyAfterMaxAttemptsOrEmptyFile() = runTest {
        FakeSourceProvider.register()
        val emptyUri = Uri.parse("content://${FakeSourceProvider.AUTHORITY}/empty")
        val ioFailUri = Uri.parse("content://${FakeSourceProvider.AUTHORITY}/io_error")

        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = ProtectPhotoWorker(appContext, workerParameters, coordinator)
        }

        val emptyWorker = TestListenableWorkerBuilder<ProtectPhotoWorker>(context)
            .setInputData(ProtectPhotoWorker.inputData(emptyUri))
            .setWorkerFactory(factory)
            .build()
        val emptyResult = emptyWorker.doWork()
        assertTrue(emptyResult is ListenableWorker.Result.Failure)
        assertEquals("EMPTY_SOURCE", (emptyResult as ListenableWorker.Result.Failure).outputData.getString(ProtectPhotoWorker.KEY_ERROR_CODE))

        val ioWorkerFirstAttempt = TestListenableWorkerBuilder<ProtectPhotoWorker>(context)
            .setInputData(ProtectPhotoWorker.inputData(ioFailUri))
            .setRunAttemptCount(0)
            .setWorkerFactory(factory)
            .build()
        assertEquals(ListenableWorker.Result.retry(), ioWorkerFirstAttempt.doWork())

        val ioWorkerFinalAttempt = TestListenableWorkerBuilder<ProtectPhotoWorker>(context)
            .setInputData(ProtectPhotoWorker.inputData(ioFailUri))
            .setRunAttemptCount(3)
            .setWorkerFactory(factory)
            .build()
        val finalResult = ioWorkerFinalAttempt.doWork()
        assertTrue(finalResult is ListenableWorker.Result.Failure)
        assertEquals("IO_ERROR", (finalResult as ListenableWorker.Result.Failure).outputData.getString(ProtectPhotoWorker.KEY_ERROR_CODE))
    }

    @Test
    fun deleteProtectedPhotoRemovesFilesAndDbRowAndIsNotResurrectedByMaintenance() = runTest {
        val bytes1 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
        val bytes2 = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 4, 5, 6)

        val p1 = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://test/p1",
            displayName = "p1.jpg",
            resolverMimeType = "image/jpeg"
        ) { ByteArrayInputStream(bytes1) }

        val p2 = coordinator.protectFromSource(
            operationId = UUID.randomUUID(),
            originalUri = "content://test/p2",
            displayName = "p2.png",
            resolverMimeType = "image/png"
        ) { ByteArrayInputStream(bytes2) }

        val entity1 = db.photoDao().findById(p1.photoId)!!
        val entity2 = db.photoDao().findById(p2.photoId)!!

        assertTrue(coordinator.deleteProtectedPhoto(p1.photoId))
        assertTrue(db.photoDao().findById(p1.photoId) == null)
        assertTrue(!storage.resolveVaultFile(entity1.vaultFileName)!!.exists())
        assertTrue(!File(vaultDir, storage.sidecarFileNameFor(entity1.vaultFileName)).exists())

        // Startup maintenance must keep p2 and must NOT resurrect p1.
        val summary = coordinator.startupMaintenance()
        assertEquals(0, summary.recoveredCount)
        assertEquals(1, db.photoDao().getAll().size)
        assertTrue(storage.resolveVaultFile(entity2.vaultFileName)!!.exists())
    }

    class FakeSourceProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
                addRow(arrayOf("test_photo.jpg"))
            }
        }

        override fun getType(uri: Uri): String = "image/jpeg"

        override fun openAssetFile(uri: Uri, mode: String): android.content.res.AssetFileDescriptor? {
            if (uri.lastPathSegment == "io_error") {
                throw IOException("Transient read error")
            }
            if (uri.lastPathSegment == "empty") {
                val pipe = ParcelFileDescriptor.createPipe()
                pipe[1].close()
                return android.content.res.AssetFileDescriptor(pipe[0], 0, 0)
            }
            throw FileNotFoundException()
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            const val AUTHORITY = "io.github.lead21pc.photoprotector.test.source"
            fun register() {
                Robolectric.buildContentProvider(FakeSourceProvider::class.java).create(AUTHORITY)
            }
        }
    }
}
