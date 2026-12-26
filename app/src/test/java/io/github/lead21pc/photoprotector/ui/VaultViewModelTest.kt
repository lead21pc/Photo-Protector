package io.github.lead21pc.photoprotector.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.lead21pc.photoprotector.R
import io.github.lead21pc.photoprotector.data.OriginalChecker
import io.github.lead21pc.photoprotector.data.PhotoRepository
import io.github.lead21pc.photoprotector.data.ProtectedPhotosDatabase
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import io.github.lead21pc.photoprotector.worker.ExportVaultWorker
import io.github.lead21pc.photoprotector.worker.FakeFolderProvider
import io.github.lead21pc.photoprotector.worker.ProtectPhotoWorker
import io.github.lead21pc.photoprotector.worker.RestorePhotoWorker
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val viewModels = mutableListOf<VaultViewModel>()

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
                ExportVaultWorker::class.java.name ->
                    ExportVaultWorker(appContext, workerParameters, db.photoDao(), coordinator)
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
        // A live ViewModel keeps querying; its failure on a closed DB would surface in unrelated tests.
        runBlocking { viewModels.forEach { it.viewModelScope.coroutineContext.job.cancelAndJoin() } }
        db.close()
        vaultDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        recoveryFlow: MutableStateFlow<VaultCoordinator.RecoverySummary?> = MutableStateFlow(null)
    ) = VaultViewModel(repository, SavedStateHandle(), recoveryFlow).also { viewModels += it }

    @Test
    fun batchPickProtectVerifyRestoreAndDeleteFlowWorksWithoutDeepHashOnRotation() = runBlocking {
        val recoveryFlow = MutableStateFlow<VaultCoordinator.RecoverySummary?>(null)
        val vm = createViewModel(recoveryFlow)
        val collectJob = launch(Dispatchers.Main) {
            vm.vaultState.collect { }
        }

        vm.onPickerUnavailable()
        assertEquals(ProtectPhase.FAILED, vm.protection.value.phase)
        assertEquals(UiText.StringResource(R.string.error_picker_unavailable), vm.protection.value.message)

        // Batch pick 2 photos
        vm.onPhotosPicked(listOf(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.SOURCE_URI_2))
        withTimeout(5_000) {
            vm.protection.first { it.phase == ProtectPhase.READY }
        }
        assertEquals(2, vm.protection.value.selectedPhotos.size)

        vm.protectSelectedPhotos()
        withTimeout(5_000) {
            vm.protection.first { it.phase == ProtectPhase.SUCCEEDED }
        }
        assertEquals(
            UiText.StringResource(R.string.protect_succeeded_batch, 2, 0),
            vm.protection.value.message
        )

        withTimeout(5_000) {
            vm.vaultState.first { it.items.size == 2 }
        }

        // Immediate foreground/rotation re-entry must NOT trigger deep SHA-256 verification.
        vm.onForeground()
        assertTrue(vm.vaultState.value.items.all { it.quickStatus == VaultStorage.QuickCheckStatus.OK })
        assertTrue(vm.vaultState.value.items.all { it.deepIntegrity == null })

        // Explicit deep verify updates integrity to VERIFIED.
        vm.runDeepVerifyAll()
        withTimeout(5_000) {
            vm.vaultState.first {
                it.deepVerifyProgress == null &&
                    it.items.all { item -> item.deepIntegrity == VaultStorage.VaultIntegrity.VERIFIED }
            }
        }

        // Restore first item copies back and preserves vault item.
        val firstPhoto = vm.vaultState.value.items.first().entity
        vm.restorePhoto(firstPhoto.id)
        withTimeout(5_000) {
            vm.vaultState.first { state ->
                val item = state.items.first { it.entity.id == firstPhoto.id }
                !item.isRestoring && item.entity.lastRestoredUri != null
            }
        }
        vm.awaitNotice(NoticeMessage(UiText.StringResource(R.string.restore_succeeded), isError = false))

        // Delete first item removes only that copy and notifies user.
        vm.deletePhoto(firstPhoto.id)
        withTimeout(5_000) {
            vm.vaultState.first { it.items.size == 1 }
        }
        vm.awaitNotice(NoticeMessage(UiText.StringResource(R.string.delete_succeeded), isError = false))
        assertFalse(vm.vaultState.value.notice?.isError ?: true)
        assertNull(storage.resolveVaultFile(firstPhoto.vaultFileName)?.takeIf { it.exists() })

        collectJob.cancel()
    }

    /** The notice is published independently of the database-driven list, so it may arrive after it. */
    private suspend fun VaultViewModel.awaitNotice(expected: NoticeMessage) {
        withTimeout(5_000) { vaultState.first { it.notice == expected } }
    }

    private suspend fun VaultViewModel.protectAndAwait(vararg uris: Uri): ProtectUiState {
        onPhotosPicked(uris.toList())
        withTimeout(5_000) { protection.first { it.phase == ProtectPhase.READY } }
        protectSelectedPhotos()
        return withTimeout(5_000) {
            protection.first { it.phase == ProtectPhase.SUCCEEDED || it.phase == ProtectPhase.FAILED }
        }
    }

    @Test
    fun oneUnreadablePhotoDoesNotDiscardTheWholeSelection() = runBlocking {
        val vm = createViewModel()

        val result = vm.protectAndAwait(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.DENIED_URI)

        assertEquals(UiText.StringResource(R.string.protect_partial_failure, 1, 0, 1), result.message)
        assertEquals(1, db.photoDao().getAll().size)

        vm.onPhotosPicked(listOf(FakeMediaProvider.DENIED_URI))
        withTimeout(5_000) { vm.protection.first { it.phase == ProtectPhase.FAILED && !it.isBusy } }
        assertEquals(UiText.StringResource(R.string.error_selection_security), vm.protection.value.message)
    }

    @Test
    fun deletingCopyReleasesItsPersistedReadGrant() = runBlocking {
        val vm = createViewModel()
        vm.protectAndAwait(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.SOURCE_URI_2)
        fun grants() = context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        assertEquals(setOf(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.SOURCE_URI_2), grants())

        val first = db.photoDao().findByOriginalUri(FakeMediaProvider.SOURCE_URI_1.toString()).single()
        assertTrue(repository.deletePhoto(first.id))

        assertEquals(setOf(FakeMediaProvider.SOURCE_URI_2), grants())
    }

    @Test
    fun copyDeletedDuringVerificationIsNotReportedAsDamaged() = runBlocking {
        val vm = createViewModel()
        val collectJob = launch(Dispatchers.Main) { vm.vaultState.collect { } }
        vm.protectAndAwait(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.SOURCE_URI_2)
        val items = withTimeout(5_000) { vm.vaultState.first { it.items.size == 2 } }.items

        // Simulates the user deleting the second copy right after the first one was verified.
        assertTrue(storage.resolveVaultFile(items[1].entity.vaultFileName)!!.delete())
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER delete_second AFTER UPDATE OF lastVerifiedAt ON protected_photos " +
                "WHEN NEW.id = ${items[0].entity.id} " +
                "BEGIN DELETE FROM protected_photos WHERE id = ${items[1].entity.id}; END"
        )

        vm.runDeepVerifyAll()
        val notice = withTimeout(5_000) { vm.vaultState.first { it.notice != null } }.notice

        assertEquals(NoticeMessage(UiText.StringResource(R.string.deep_verify_all_ok, 1), isError = false), notice)
        collectJob.cancel()
    }

    @Test
    fun exportReportsResultAndReleasesOnlyTheFolderGrant() = runBlocking {
        val folder = File(context.cacheDir, "export_${UUID.randomUUID()}").apply { mkdirs() }
        FakeFolderProvider.install(folder)
        val vm = createViewModel()
        val collectJob = launch(Dispatchers.Main) { vm.vaultState.collect { } }
        vm.protectAndAwait(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.SOURCE_URI_2)

        vm.exportVault(FakeFolderProvider.treeUri)
        val state = withTimeout(5_000) { vm.vaultState.first { it.notice != null && it.exportProgress == null } }

        val exportFolder = folder.listFiles()!!.single()
        assertEquals(
            NoticeMessage(UiText.StringResource(R.string.export_succeeded, 2, exportFolder.name), isError = false),
            state.notice
        )
        assertEquals(3, exportFolder.listFiles()!!.size)
        assertEquals(
            setOf(FakeMediaProvider.SOURCE_URI_1, FakeMediaProvider.SOURCE_URI_2),
            context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        )
        collectJob.cancel()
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
            if (uri == DENIED_URI) throw SecurityException("Permission revoked")
            val name = if (uri == SOURCE_URI_2) "receipt.png" else "vacation.png"
            addRow(arrayOf(name))
        }

        override fun getType(uri: Uri): String = "image/png"

        override fun insert(uri: Uri, values: ContentValues?): Uri {
            restoredFile = File.createTempFile("vm_restore_", ".png").apply { deleteOnExit() }
            return Uri.withAppendedPath(RESTORE_COLLECTION_URI, "500")
        }

        override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
            if (uri == SOURCE_URI_1 || uri == SOURCE_URI_2) {
                val extraByte: Byte = if (uri == SOURCE_URI_2) 99 else 4
                val src = File.createTempFile("vm_src_", ".png").apply {
                    writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, extraByte))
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
            val SOURCE_URI_1: Uri = Uri.parse("content://$AUTHORITY/source/1")
            val SOURCE_URI_2: Uri = Uri.parse("content://$AUTHORITY/source/2")
            val DENIED_URI: Uri = Uri.parse("content://$AUTHORITY/source/denied")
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
