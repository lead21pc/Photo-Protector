package io.github.lead21pc.photoprotector.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultSidecar
import io.github.lead21pc.photoprotector.storage.VaultStorage
import io.github.lead21pc.photoprotector.worker.ExportJournal
import io.github.lead21pc.photoprotector.worker.ExportVaultWorker
import io.github.lead21pc.photoprotector.worker.ProtectPhotoWorker
import io.github.lead21pc.photoprotector.worker.RestorePhotoWorker
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

class PhotoRepository(
    private val context: Context,
    private val dao: PhotoDao,
    private val coordinator: VaultCoordinator,
    private val originalChecker: OriginalChecker,
    private val workManager: WorkManager
) {
    data class DeepVerifyProgress(
        val completed: Int,
        val total: Int,
        val latestPhotoId: Long?,
        val latestIntegrity: VaultStorage.VaultIntegrity?
    )

    data class OriginalCheckUpdate(
        val photoId: Long,
        val status: OriginalChecker.OriginalStatus
    )

    fun observeAll(): Flow<List<ProtectedPhotoEntity>> = dao.observeAll()

    suspend fun readDisplayName(uri: Uri): String = withContext(Dispatchers.IO) {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) {
            "Unsupported URI: $uri"
        }
        val raw = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
        VaultSidecar.sanitizeDisplayName(raw)
    }

    suspend fun enqueueProtect(originalUri: Uri): UUID = withContext(Dispatchers.IO) {
        require(originalUri.scheme == "content" && !originalUri.authority.isNullOrBlank()) {
            "Unsupported URI: $originalUri"
        }
        try {
            context.contentResolver.takePersistableUriPermission(
                originalUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: SecurityException) {
            // Some transient picker providers do not allow persistable grants; Protect can still copy now.
            Log.w(TAG, "Persistable permission not granted by provider: ${e.javaClass.simpleName}")
        }

        val name = ProtectPhotoWorker.uniqueWorkName(originalUri)
        val request = OneTimeWorkRequestBuilder<ProtectPhotoWorker>()
            .setInputData(ProtectPhotoWorker.inputData(originalUri))
            .build()

        workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
        workManager.getWorkInfosForUniqueWorkFlow(name).first { it.isNotEmpty() }.first().id
    }

    suspend fun enqueueRestore(photoId: Long): UUID = withContext(Dispatchers.IO) {
        val name = RestorePhotoWorker.uniqueWorkName(photoId)
        val request = OneTimeWorkRequestBuilder<RestorePhotoWorker>()
            .setInputData(RestorePhotoWorker.inputData(photoId))
            .build()

        workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
        workManager.getWorkInfosForUniqueWorkFlow(name).first { it.isNotEmpty() }.first().id
    }

    suspend fun runningExportId(): UUID? =
        workManager.getWorkInfosForUniqueWorkFlow(ExportVaultWorker.UNIQUE_WORK_NAME).first()
            .firstOrNull { !it.state.isFinished }?.id

    /** Starts exporting to [folder], or returns the export that is already running. */
    suspend fun enqueueExport(folder: Uri): UUID = withContext(Dispatchers.IO) {
        runningExportId()?.let { return@withContext it }
        try {
            context.contentResolver.takePersistableUriPermission(folder, ExportVaultWorker.FOLDER_GRANT_FLAGS)
        } catch (e: SecurityException) {
            // The export can still run now, but could not resume after the app process ends.
            Log.w(TAG, "Persistable folder permission not granted: ${e.javaClass.simpleName}")
        }
        // A cancelled export leaves these behind.
        ExportVaultWorker.releaseFolderGrants(context, keep = folder)
        ExportJournal.deleteAll(context)

        val request = OneTimeWorkRequestBuilder<ExportVaultWorker>()
            .setInputData(ExportVaultWorker.inputData(folder))
            .build()
        workManager.enqueueUniqueWork(ExportVaultWorker.UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request).await()
        request.id
    }

    fun cancelExport() {
        workManager.cancelUniqueWork(ExportVaultWorker.UNIQUE_WORK_NAME)
    }

    fun observeWork(id: UUID): Flow<WorkInfo?> = workManager.getWorkInfoByIdFlow(id)

    fun quickCheck(photo: ProtectedPhotoEntity): VaultStorage.QuickCheckStatus =
        coordinator.quickCheck(photo)

    fun deepVerifyAll(photos: List<ProtectedPhotoEntity>): Flow<DeepVerifyProgress> = flow {
        val total = photos.size
        if (total == 0) {
            emit(DeepVerifyProgress(completed = 0, total = 0, latestPhotoId = null, latestIntegrity = null))
            return@flow
        }
        var completed = 0
        for (photo in photos) {
            currentCoroutineContext().ensureActive()
            val integrity = withContext(Dispatchers.IO) {
                coordinator.deepVerifyAndRecord(photo)
            }
            completed++
            emit(DeepVerifyProgress(completed, total, photo.id, integrity))
        }
    }

    fun checkOriginals(photos: List<ProtectedPhotoEntity>): Flow<OriginalCheckUpdate> = flow {
        for (photo in photos) {
            currentCoroutineContext().ensureActive()
            val status = originalChecker.check(photo.originalUri)
            emit(OriginalCheckUpdate(photo.id, status))
        }
    }

    suspend fun deletePhoto(photoId: Long): Boolean = withContext(Dispatchers.IO) {
        val removed = coordinator.deleteProtectedPhoto(photoId) ?: return@withContext false
        releaseReadGrantIfUnused(removed.originalUri)
        true
    }

    /** Android caps persisted grants per app and evicts the oldest, so do not hold ones no copy needs. */
    private suspend fun releaseReadGrantIfUnused(originalUri: String) {
        if (originalUri.isBlank() || dao.findByOriginalUri(originalUri).isNotEmpty()) return
        try {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(originalUri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // No persisted grant was held for this URI.
        }
    }

    companion object {
        private const val TAG = "PhotoRepository"
    }
}
