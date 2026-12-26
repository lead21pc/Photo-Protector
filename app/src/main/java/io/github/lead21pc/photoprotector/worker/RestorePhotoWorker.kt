package io.github.lead21pc.photoprotector.worker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.system.ErrnoException
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import io.github.lead21pc.photoprotector.data.PhotoDao
import io.github.lead21pc.photoprotector.storage.MimeDetector
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Restores a verified vault copy into `Pictures/ProtectedPhotos` via MediaStore:
 * 1. Deep-verifies the vault copy's SHA-256 before writing anything externally.
 * 2. Creates a pending MediaStore entry (`IS_PENDING = 1`).
 * 3. Streams bytes and verifies the destination stream's SHA-256 WHILE still pending.
 * 4. Publishes (`IS_PENDING = 0`) only after destination verification passes.
 * 5. Records restoration provenance in Room while preserving `originalUri` and the vault file.
 */
class RestorePhotoWorker(
    appContext: Context,
    params: WorkerParameters,
    private val dao: PhotoDao,
    private val coordinator: VaultCoordinator,
    private val targetCollectionUri: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val photoId = inputData.getLong(KEY_PHOTO_ID, -1L)
        if (photoId <= 0L) return@withContext failureResult("INVALID_INPUT")

        val entity = dao.findById(photoId)
            ?: return@withContext failureResult("RECORD_NOT_FOUND")

        val integrity = coordinator.deepVerifyAndRecord(entity)
        if (integrity != VaultStorage.VaultIntegrity.VERIFIED) {
            return@withContext failureResult("VAULT_INVALID")
        }

        val vaultFile = coordinator.storage.resolveVaultFile(entity.vaultFileName)
            ?: return@withContext failureResult("VAULT_INVALID")

        val resolver = applicationContext.contentResolver
        val restoreDisplayName = MimeDetector.ensureFileNameWithExtension(entity.displayName, entity.mimeType)
        val pendingValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, restoreDisplayName)
            put(MediaStore.Images.Media.MIME_TYPE, entity.mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/ProtectedPhotos")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        var insertedUri: Uri? = null
        var published = false
        try {
            insertedUri = resolver.insert(targetCollectionUri, pendingValues)
                ?: throw IOException("Failed to insert MediaStore entry")

            currentCoroutineContext().ensureActive()
            resolver.openOutputStream(insertedUri)?.use { output ->
                vaultFile.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                    output.flush()
                }
            } ?: throw IOException("Failed to open MediaStore output stream")

            // Verify destination bytes WHILE IS_PENDING is still 1 so corrupt output is never published.
            currentCoroutineContext().ensureActive()
            val destinationHash = resolver.openInputStream(insertedUri)?.use { input ->
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    digest.update(buffer, 0, count)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            } ?: throw RestoreVerificationException("Cannot reopen pending destination stream")

            if (destinationHash != entity.sha256) {
                throw RestoreVerificationException("Destination SHA-256 mismatch")
            }

            currentCoroutineContext().ensureActive()
            val publishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            // Zero rows means the item is still pending: invisible in the gallery and later purged.
            if (resolver.update(insertedUri, publishValues, null, null) != 1) {
                throw IOException("MediaStore did not publish the restored entry")
            }
            published = true

            // The photo is in the gallery now. Reporting failure would only make the user restore a duplicate.
            withContext(NonCancellable) {
                try {
                    dao.recordRestore(entity.id, insertedUri.toString(), System.currentTimeMillis())
                } catch (e: SQLiteException) {
                    Log.w(TAG, "Restored, but could not record it: ${e.javaClass.simpleName}")
                }
            }

            successResult(entity.id, insertedUri.toString())
        } catch (cancelled: CancellationException) {
            if (!published && insertedUri != null) {
                withContext(NonCancellable) {
                    runCatching { resolver.delete(insertedUri, null, null) }
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            if (!published && insertedUri != null) {
                withContext(NonCancellable) {
                    runCatching { resolver.delete(insertedUri, null, null) }
                }
            }
            when (failure) {
                is RestoreVerificationException -> failureResult("RESTORE_VERIFY_FAILED")
                is SecurityException -> failureResult("ACCESS_DENIED")
                is ErrnoException, is IOException -> if (runAttemptCount < MAX_TRANSIENT_RETRIES) {
                    Result.retry()
                } else {
                    failureResult("IO_ERROR")
                }
                else -> {
                    Log.e(TAG, "Restore failed unexpectedly: ${failure.javaClass.simpleName}")
                    failureResult("UNEXPECTED_ERROR")
                }
            }
        }
    }

    companion object {
        private const val TAG = "RestorePhotoWorker"
        private const val MAX_TRANSIENT_RETRIES = 2

        const val KEY_PHOTO_ID = "photo_id"
        const val KEY_RESTORED_URI = "restored_uri"
        const val KEY_ERROR_CODE = "error_code"

        fun inputData(photoId: Long) = Data.Builder()
            .putLong(KEY_PHOTO_ID, photoId)
            .build()

        fun uniqueWorkName(photoId: Long) = "restore_$photoId"

        private fun successResult(photoId: Long, restoredUri: String) = Result.success(
            Data.Builder()
                .putLong(KEY_PHOTO_ID, photoId)
                .putString(KEY_RESTORED_URI, restoredUri)
                .build()
        )

        private fun failureResult(code: String) = Result.failure(
            Data.Builder().putString(KEY_ERROR_CODE, code).build()
        )
    }
}

class RestoreVerificationException(message: String) : IOException(message)
