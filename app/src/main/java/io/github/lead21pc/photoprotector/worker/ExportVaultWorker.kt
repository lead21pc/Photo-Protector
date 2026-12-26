package io.github.lead21pc.photoprotector.worker

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import io.github.lead21pc.photoprotector.data.PhotoDao
import io.github.lead21pc.photoprotector.storage.MimeDetector
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Exports every intact vault copy as an ordinary image file into a new folder inside a folder the user
 * picked, so the photos survive an uninstall or, on removable or cloud storage, the loss of the device.
 *
 * - Each vault copy is verified before, and each exported file after writing.
 * - Always creates a new folder, so nothing that already exists at the destination is overwritten.
 * - Adds a `SHA256SUMS.txt` that `sha256sum -c` can check without this app.
 */
class ExportVaultWorker(
    appContext: Context,
    params: WorkerParameters,
    private val dao: PhotoDao,
    private val coordinator: VaultCoordinator
) : CoroutineWorker(appContext, params) {

    private val resolver = appContext.contentResolver

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val tree = inputData.getString(KEY_TREE_URI)?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" && DocumentsContract.isTreeUri(it) }
            ?: return@withContext failureResult("INVALID_INPUT", exported = 0)

        val journal = ExportJournal.forWork(applicationContext, id)
        val result = try {
            export(tree, journal)
        } catch (cancelled: CancellationException) {
            // The system may only have paused this job, so keep the journal and the folder grant.
            throw cancelled
        } catch (failure: Exception) {
            resultFor(failure, journal)
        }
        if (result != Result.retry()) {
            journal.delete()
            releaseFolderGrants(applicationContext, keep = null)
        }
        result
    }

    private suspend fun export(tree: Uri, journal: ExportJournal): Result {
        val folder = journal.folder ?: run {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = "ProtectedPhotos-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            createDocument(parent, DocumentsContract.Document.MIME_TYPE_DIR, name).also(journal::recordFolder)
        }
        journal.unfinished?.let(::deleteQuietly)

        val photos = dao.getAll()
        val usedNames = journal.exported.values.mapTo(mutableSetOf()) { it.name.lowercase(Locale.ROOT) }
        var skipped = 0
        reportProgress(journal.exported.size, photos.size)

        for (photo in photos) {
            currentCoroutineContext().ensureActive()
            if (photo.id in journal.exported) continue

            val source = coordinator.storage.resolveVaultFile(photo.vaultFileName)
            val integrity = coordinator.storage.deepVerify(photo.vaultFileName, photo.sha256)
            if (source == null || integrity != VaultStorage.VaultIntegrity.VERIFIED) {
                // A copy the user deleted meanwhile is not a problem to report.
                if (dao.findById(photo.id) != null) skipped++
                continue
            }

            val requestedName = uniqueName(
                MimeDetector.ensureFileNameWithExtension(photo.displayName, photo.mimeType),
                usedNames
            )
            val actualName = writeVerified(folder, photo.mimeType, requestedName, source, photo.sha256, journal)
            usedNames += requestedName.lowercase(Locale.ROOT)
            usedNames += actualName.lowercase(Locale.ROOT)
            journal.recordDone(photo.id, ExportJournal.ExportedFile(actualName, photo.sha256))
            reportProgress(journal.exported.size + skipped, photos.size)
        }

        if (journal.exported.isEmpty()) {
            deleteQuietly(folder)
            return failureResult("NOTHING_TO_EXPORT", exported = 0)
        }
        writeChecksums(folder, journal)
        return Result.success(
            Data.Builder()
                .putInt(KEY_EXPORTED, journal.exported.size)
                .putInt(KEY_SKIPPED, skipped)
                .putString(KEY_FOLDER_NAME, readDisplayName(folder) ?: "ProtectedPhotos")
                .build()
        )
    }

    /** Returns the file name the provider really used, which may differ from [name]. */
    private suspend fun writeVerified(
        folder: Uri,
        mimeType: String,
        name: String,
        source: File,
        sha256: String,
        journal: ExportJournal
    ): String {
        val document = createDocument(folder, mimeType, name)
        var verified = false
        try {
            journal.recordStart(document)
            if (resolver.copyAndHashDestination(source, document) != sha256) {
                throw IOException("Exported file failed SHA-256 verification")
            }
            verified = true
        } finally {
            if (!verified) deleteQuietly(document)
        }
        return readDisplayName(document) ?: name
    }

    private suspend fun writeChecksums(folder: Uri, journal: ExportJournal) {
        val content = journal.exported.values
            .joinToString("") { "${it.sha256}  ${it.name}\n" }
            .toByteArray(Charsets.UTF_8)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
        val temp = File.createTempFile("checksums", null, applicationContext.cacheDir)
        try {
            temp.writeBytes(content)
            writeVerified(folder, "text/plain", CHECKSUM_FILE_NAME, temp, sha256, journal)
        } finally {
            temp.delete()
        }
    }

    private fun createDocument(parent: Uri, mimeType: String, name: String): Uri =
        DocumentsContract.createDocument(resolver, parent, mimeType, name)
            ?: throw IOException("Destination did not create the document")

    private fun deleteQuietly(document: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, document)
        } catch (e: Exception) {
            Log.w(TAG, "Could not remove unfinished export document: ${e.javaClass.simpleName}")
        }
    }

    private fun readDisplayName(document: Uri): String? = try {
        resolver.query(document, arrayOf(OpenableColumns.DISPLAY_NAME), null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (e: Exception) {
        Log.w(TAG, "Could not read exported document name: ${e.javaClass.simpleName}")
        null
    }

    private suspend fun reportProgress(completed: Int, total: Int) {
        setProgress(Data.Builder().putInt(KEY_COMPLETED, completed).putInt(KEY_TOTAL, total).build())
    }

    private fun resultFor(failure: Exception, journal: ExportJournal): Result {
        val exported = journal.exported.size
        return when {
            failure is SecurityException -> failureResult("ACCESS_DENIED", exported)
            isOutOfSpace(failure) -> failureResult("NO_SPACE", exported)
            failure is IOException -> {
                val recorded = runCatching { journal.recordFailure() }.isSuccess
                if (recorded && journal.consecutiveFailures <= MAX_TRANSIENT_RETRIES) {
                    Result.retry()
                } else {
                    failureResult("DESTINATION_ERROR", exported)
                }
            }
            else -> {
                Log.e(TAG, "Export failed unexpectedly: ${failure.javaClass.simpleName}")
                failureResult("UNEXPECTED_ERROR", exported)
            }
        }
    }

    companion object {
        private const val TAG = "ExportVaultWorker"
        private const val MAX_TRANSIENT_RETRIES = 2

        const val UNIQUE_WORK_NAME = "export_vault"
        const val CHECKSUM_FILE_NAME = "SHA256SUMS.txt"
        const val KEY_TREE_URI = "tree_uri"
        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_EXPORTED = "exported"
        const val KEY_SKIPPED = "skipped"
        const val KEY_FOLDER_NAME = "folder_name"
        const val KEY_ERROR_CODE = "error_code"

        fun inputData(tree: Uri) = Data.Builder().putString(KEY_TREE_URI, tree.toString()).build()

        /** Photo grants are read-only single documents, so a writable tree can only be an export folder. */
        fun releaseFolderGrants(context: Context, keep: Uri?) {
            val resolver = context.contentResolver
            for (permission in resolver.persistedUriPermissions.toList()) {
                if (!permission.isWritePermission || permission.uri == keep) continue
                if (!DocumentsContract.isTreeUri(permission.uri)) continue
                try {
                    resolver.releasePersistableUriPermission(permission.uri, FOLDER_GRANT_FLAGS)
                } catch (_: SecurityException) {
                    // Already released.
                }
            }
        }

        const val FOLDER_GRANT_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** Case-insensitive, because SD cards and USB drives usually are. */
        internal fun uniqueName(name: String, usedLowercase: Set<String>): String {
            val base = name.substringBeforeLast('.')
            val extension = name.substring(base.length)
            return generateSequence(1) { it + 1 }
                .map { if (it == 1) name else "$base ($it)$extension" }
                .first { it.lowercase(Locale.ROOT) !in usedLowercase }
        }

        private fun isOutOfSpace(failure: Throwable): Boolean =
            generateSequence(failure) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

        private fun failureResult(code: String, exported: Int) = Result.failure(
            Data.Builder().putString(KEY_ERROR_CODE, code).putInt(KEY_EXPORTED, exported).build()
        )
    }
}
