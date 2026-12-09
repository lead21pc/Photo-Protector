package io.github.lead21pc.photoprotector.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.lead21pc.photoprotector.data.OriginalChecker
import io.github.lead21pc.photoprotector.data.PhotoRepository
import io.github.lead21pc.photoprotector.data.ProtectedPhotosDatabase
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import io.github.lead21pc.photoprotector.worker.ProtectPhotoWorker
import io.github.lead21pc.photoprotector.worker.RestorePhotoWorker
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class VaultViewModelTest {

    private lateinit var context: Context
    private lateinit var db: ProtectedPhotosDatabase
    private lateinit var vaultDir: File
    private lateinit var storage: VaultStorage
    private lateinit var coordinator: VaultCoordinator
    private lateinit var repository: PhotoRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ProtectedPhotosDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        vaultDir = File(context.filesDir, "vm_test_${UUID.randomUUID()}")
        val marker = File(context.filesDir, "marker_${UUID.randomUUID()}")
        storage = VaultStorage(vaultDir) { }
        coordinator = VaultCoordinator(storage, db.photoDao(), marker)

        FakeMediaProvider.register()
        FakeMediaProvider.reset()

        val workerFactory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker? = when (workerClassName) {
                ProtectPhotoWorker::class.java.name ->
                    ProtectPhotoWorker(appContext, workerParameters, coordinator)
                RestorePhotoWorker::class.java.name ->
                    RestorePhotoWorker(
                        appContext = appContext,
                        params = workerParameters,
                        dao = db.photoDao(),
                        coordinator = coordinator,
                        targetCollectionUri = FakeMediaProvider.RESTORE_COLLECTION_URI
                    )
                else -> null
            }
        }

        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .setTaskExecutor(SynchronousExecutor())
            .setWorkerFactory(workerFactory)
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)

        repository = PhotoRepository(
            context = context,
            dao = db.photoDao(),
            coordinator = coordinator,
            originalChecker = OriginalChecker(context),
            workManager = WorkManager.getInstance(context)
        )
    }

    @After
    fun tearDown() {
        db.close()
        vaultDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun pickProtectDeepVerifyAndRestoreFlowWorksAndRotationDoesNotTriggerDeepHash() = runBlocking {
        val recoveryFlow = MutableStateFlow<VaultCoordinator.RecoverySummary?>(null)
        val vm = VaultViewModel(repository, SavedStateHandle(), recoveryFlow)
        val collectJob = launch(Dispatchers.Main) {
            vm.vaultState.collect { }
        }

        vm.onPickerUnavailable()
        assertEquals(ProtectPhase.FAILED, vm.protection.value.phase)

        val uri = FakeMediaProvider.SOURCE_URI
        vm.onPhotoPicked(uri)
        withTimeout(5_000) {
            vm.protection.first { it.phase == ProtectPhase.READY }
        }
        assertEquals("vacation.png", vm.protection.value.displayName)

        vm.protectSelectedPhoto()
        withTimeout(5_000) {
            vm.protection.first { it.phase == ProtectPhase.SUCCEEDED }
        }
        withTimeout(5_000) {
            vm.vaultState.first { it.items.size == 1 }
        }

        // Immediate foreground/rotation re-entry must NOT trigger deep SHA-256 verification.
        vm.onForeground()
        val beforeDeepVerify = vm.vaultState.value.items.single()
        assertEquals(VaultStorage.QuickCheckStatus.OK, beforeDeepVerify.quickStatus)
        assertNull(beforeDeepVerify.deepIntegrity)

        // Explicit deep verify updates integrity to VERIFIED.
        vm.runDeepVerifyAll()
        withTimeout(5_000) {
            vm.vaultState.first {
                it.deepVerifyProgress == null &&
                    it.items.singleOrNull()?.deepIntegrity == VaultStorage.VaultIntegrity.VERIFIED
            }
        }

        // Restore copies back and preserves vault item.
        val photoId = vm.vaultState.value.items.single().entity.id
        vm.restorePhoto(photoId)
        withTimeout(5_000) {
            vm.vaultState.first {
                !it.items.single().isRestoring &&
                    it.items.single().entity.lastRestoredUri != null
            }
        }
        assertTrue(vm.vaultState.value.noticeMessage?.contains("Pictures/ProtectedPhotos") == true)
        assertFalseIsError(vm.vaultState.value.noticeIsError)

        collectJob.cancel()
    }

    private fun assertFalseIsError(value: Boolean) {
        assertTrue("Expected non-error notice", !value)
    }

    class FakeMediaProvider : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
            addRow(arrayOf("vacation.png"))
        }

        override fun getType(uri: Uri): String = "image/png"

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            restoredFile = File.createTempFile("vm_restore_", ".png").apply { deleteOnExit() }
            return Uri.withAppendedPath(RESTORE_COLLECTION_URI, "500")
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            if (uri == SOURCE_URI) {
                val src = File.createTempFile("vm_src_", ".png").apply {
                    writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4))
                    deleteOnExit()
                }
                return AssetFileDescriptor(
                    ParcelFileDescriptor.open(src, ParcelFileDescriptor.MODE_READ_ONLY),
                    0,
                    src.length()
                )
            }
            val target = restoredFile ?: throw IllegalStateException("No restored file")
            return if (mode.contains("w")) {
                AssetFileDescriptor(
                    ParcelFileDescriptor.open(
                        target,
                        ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY
                    ),
                    0,
                    AssetFileDescriptor.UNKNOWN_LENGTH
                )
            } else {
                AssetFileDescriptor(
                    ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY),
                    0,
                    target.length()
                )
            }
        }

        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 1
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 1

        companion object {
            const val AUTHORITY = "io.github.lead21pc.photoprotector.test.vmprovider"
            val SOURCE_URI: Uri = Uri.parse("content://$AUTHORITY/source/1")
            val RESTORE_COLLECTION_URI: Uri = Uri.parse("content://$AUTHORITY/mediastore")
            var restoredFile: File? = null

            fun register() {
                Robolectric.buildContentProvider(FakeMediaProvider::class.java).create(AUTHORITY)
            }

            fun reset() {
                restoredFile?.delete()
                restoredFile = null
            }
        }
    }
}
