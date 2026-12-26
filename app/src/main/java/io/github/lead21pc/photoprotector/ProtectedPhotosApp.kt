package io.github.lead21pc.photoprotector

import android.app.Application
import android.content.Context
import android.system.Os
import android.system.OsConstants
import android.util.Log
import androidx.room.Room
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import io.github.lead21pc.photoprotector.data.OriginalChecker
import io.github.lead21pc.photoprotector.data.PhotoDao
import io.github.lead21pc.photoprotector.data.PhotoRepository
import io.github.lead21pc.photoprotector.data.ProtectedPhotosDatabase
import io.github.lead21pc.photoprotector.data.SafeOpenHelperFactory
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import io.github.lead21pc.photoprotector.ui.ThumbnailLoader
import io.github.lead21pc.photoprotector.worker.ExportVaultWorker
import io.github.lead21pc.photoprotector.worker.ProtectPhotoWorker
import io.github.lead21pc.photoprotector.worker.RestorePhotoWorker
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ProtectedPhotosApp : Application(), Configuration.Provider {

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val maintenanceMutex = Mutex()

    private val markerFile: File by lazy {
        File(filesDir, "vault_rebuild_needed")
    }

    val database: ProtectedPhotosDatabase by lazy {
        Room.databaseBuilder(this, ProtectedPhotosDatabase::class.java, "protected_photos.db")
            .openHelperFactory(
                SafeOpenHelperFactory(this, markerFile, onCorruptionDetected = ::launchVaultMaintenance)
            )
            .build()
    }

    val vaultStorage: VaultStorage by lazy {
        VaultStorage(File(filesDir, "protected_vault")) { directory ->
            val descriptor = Os.open(directory.absolutePath, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        }
    }

    val vaultCoordinator: VaultCoordinator by lazy {
        VaultCoordinator(vaultStorage, database.photoDao(), markerFile)
    }

    val originalChecker: OriginalChecker by lazy {
        OriginalChecker(this)
    }

    val repository: PhotoRepository by lazy {
        PhotoRepository(
            context = this,
            dao = database.photoDao(),
            coordinator = vaultCoordinator,
            originalChecker = originalChecker,
            workManager = WorkManager.getInstance(this)
        )
    }

    val thumbnailLoader: ThumbnailLoader by lazy {
        ThumbnailLoader(vaultStorage)
    }

    private val _recoverySummary = MutableStateFlow<VaultCoordinator.RecoverySummary?>(null)
    val recoverySummary: StateFlow<VaultCoordinator.RecoverySummary?> = _recoverySummary.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        launchVaultMaintenance()
    }

    /** Runs at startup, and again if SQLite corruption is only detected later in the process lifetime. */
    private fun launchVaultMaintenance() {
        applicationScope.launch {
            try {
                val summary = maintenanceMutex.withLock { vaultCoordinator.startupMaintenance() }
                if (summary.recoveredCount > 0) {
                    _recoverySummary.value = summary
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.e(TAG, "Vault maintenance failed: ${failure.javaClass.simpleName}")
            }
        }
    }

    fun dismissRecoverySummary() {
        _recoverySummary.value = null
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(Log.INFO)
            .setWorkerFactory(AppWorkerFactory(database.photoDao(), vaultCoordinator))
            .build()

    private class AppWorkerFactory(
        private val dao: PhotoDao,
        private val coordinator: VaultCoordinator
    ) : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters
        ): ListenableWorker? = when (workerClassName) {
            ProtectPhotoWorker::class.java.name ->
                ProtectPhotoWorker(appContext, workerParameters, coordinator)
            RestorePhotoWorker::class.java.name ->
                RestorePhotoWorker(appContext, workerParameters, dao, coordinator)
            ExportVaultWorker::class.java.name ->
                ExportVaultWorker(appContext, workerParameters, dao, coordinator)
            else -> null
        }
    }

    companion object {
        private const val TAG = "ProtectedPhotosApp"
    }
}
