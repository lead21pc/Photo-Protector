package io.github.lead21pc.photoprotector.worker

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import io.github.lead21pc.photoprotector.storage.EmptyPhotoException
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultIntegrityException
import io.github.lead21pc.photoprotector.storage.VaultSidecar
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProtectPhotoWorker(
    appContext: Context,
    params: WorkerParameters,
    private val coordinator: VaultCoordinator
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val originalValue = inputData.getString(KEY_ORIGINAL_URI)
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext failureResult("INVALID_INPUT")
            val original = Uri.parse(originalValue)
            if (original.scheme != "content" || original.authority.isNullOrBlank()) {
                return@withContext failureResult("INVALID_INPUT")
            }

            val resolver = applicationContext.contentResolver
            val displayName = readSanitizedDisplayName(original)
            val resolverMime = resolver.getType(original)

            val outcome = coordinator.protectFromSource(
                operationId = id,
                originalUri = originalValue,
                displayName = displayName,
                resolverMimeType = resolverMime,
                openSource = {
                    resolver.openInputStream(original)
                        ?: throw FileNotFoundException("Source stream unavailable")
                }
            )
            successResult(outcome.photoId, outcome.alreadyProtected)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            when (failure) {
                is EmptyPhotoException -> failureResult("EMPTY_SOURCE")
                is VaultIntegrityException -> failureResult("INTEGRITY_ERROR")
                is SecurityException -> failureResult("ACCESS_DENIED")
                is FileNotFoundException -> failureResult("FILE_UNAVAILABLE")
                is IllegalArgumentException -> failureResult("PROVIDER_ERROR")
                is SQLiteException -> if (runAttemptCount < MAX_TRANSIENT_RETRIES) {
                    Result.retry()
                } else {
                    failureResult("DATABASE_ERROR")
                }
                is ErrnoException, is IOException -> if (runAttemptCount < MAX_TRANSIENT_RETRIES) {
                    Result.retry()
                } else {
                    failureResult("IO_ERROR")
                }
                else -> {
                    Log.e(TAG, "Protect failed unexpectedly: ${failure.javaClass.simpleName}")
                    failureResult("UNEXPECTED_ERROR")
                }
            }
        }
    }

    private fun readSanitizedDisplayName(uri: Uri): String {
        val raw = applicationContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
        return VaultSidecar.sanitizeDisplayName(raw)
    }

    companion object {
        private const val TAG = "ProtectPhotoWorker"
        private const val MAX_TRANSIENT_RETRIES = 3

        const val KEY_ORIGINAL_URI = "original_uri"
        const val KEY_PHOTO_ID = "photo_id"
        const val KEY_ERROR_CODE = "error_code"
        const val KEY_ALREADY_PROTECTED = "already_protected"

        private fun successResult(photoId: Long, alreadyProtected: Boolean) = Result.success(
            Data.Builder()
                .putLong(KEY_PHOTO_ID, photoId)
                .putBoolean(KEY_ALREADY_PROTECTED, alreadyProtected)
                .build()
        )

        private fun failureResult(code: String) = Result.failure(
            Data.Builder().putString(KEY_ERROR_CODE, code).build()
        )

        fun inputData(uri: Uri) = Data.Builder()
            .putString(KEY_ORIGINAL_URI, uri.toString())
            .build()

        fun uniqueWorkName(uri: Uri): String =
            "protect_" + MessageDigest.getInstance("SHA-256")
                .digest(uri.toString().toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
    }
}
