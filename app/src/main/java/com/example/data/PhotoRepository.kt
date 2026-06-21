package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

class PhotoRepository(private val context: Context) {
    private val database = PhotoDatabase.getDatabase(context)
    private val photoDao = database.photoDao

    val allPhotos: Flow<List<PhotoEntity>> = photoDao.getAllPhotos()

    suspend fun getPhotoById(id: Long): PhotoEntity? = withContext(Dispatchers.IO) {
        photoDao.getPhotoById(id)
    }

    suspend fun deletePhoto(photo: PhotoEntity) = withContext(Dispatchers.IO) {
        // Delete the backup file
        try {
            val file = File(photo.backupUri)
            if (file.exists()) {
                file.delete()
            }
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to delete backup file: ${e.message}")
        }
        // Delete from database
        photoDao.deletePhotoById(photo.id)
    }

    /**
     * Copy selected photo from [uri] into application-managed storage,
     * compute its SHA-256 hash, query its display name, and save to Room.
     * Returns the generated PhotoEntity or null if failed.
     */
    suspend fun protectPhoto(uri: Uri): PhotoEntity? = withContext(Dispatchers.IO) {
        try {
            val contentResolver = context.contentResolver

            // 1. Get Display Name
            val displayName = queryDisplayName(context, uri)

            // 2. Create app-managed folder for backups
            val backupFolder = File(context.filesDir, "protected_photos")
            if (!backupFolder.exists()) {
                backupFolder.mkdirs()
            }

            // Create a unique file name to avoid overwriting files with identical display names
            val fileExtension = getFileExtension(displayName)
            val uniqueFileName = "protected_${UUID.randomUUID()}$fileExtension"
            val backupFile = File(backupFolder, uniqueFileName)

            // 3. Open streams and copy while computing SHA-256 hash
            val digest = MessageDigest.getInstance("SHA-256")
            val inputStream: InputStream? = contentResolver.openInputStream(uri)
            
            if (inputStream == null) {
                Log.e("PhotoRepository", "Failed to open input stream for Uri: $uri")
                return@withContext null
            }

            backupFile.outputStream().use { outputStream ->
                inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        outputStream.write(buffer, 0, bytesRead)
                        digest.update(buffer, 0, bytesRead)
                    }
                }
            }

            val sha256Hash = bytesToHex(digest.digest())

            // 4. Check if we already have a protected photo with this exact hash
            val existingPhoto = photoDao.getPhotoByHash(sha256Hash)
            if (existingPhoto != null) {
                // If it already exists, we don't need the duplicate backup file, clean it up!
                if (backupFile.exists()) {
                    backupFile.delete()
                }
                // Return existing photo
                return@withContext existingPhoto
            }

            // 5. Create and Save Entity
            val photoEntity = PhotoEntity(
                originalUri = uri.toString(),
                backupUri = backupFile.absolutePath,
                displayName = displayName,
                sha256 = sha256Hash,
                createdTimestamp = System.currentTimeMillis()
            )

            val insertedId = photoDao.insertPhoto(photoEntity)
            photoEntity.copy(id = insertedId)
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Error protecting photo: ${e.message}", e)
            null
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String {
        var name = ""
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIndex) ?: ""
                }
            }
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to query display name: ${e.message}")
        }

        if (name.isEmpty()) {
            name = uri.lastPathSegment ?: "unknown_file_${System.currentTimeMillis()}"
        }
        return name
    }

    private fun getFileExtension(fileName: String): String {
        val lastDotIndex = fileName.lastIndexOf('.')
        return if (lastDotIndex != -1 && lastDotIndex < fileName.length - 1) {
            fileName.substring(lastDotIndex)
        } else {
            ".jpg" // Default extension fallback
        }
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        val hexArray = "0123456789abcdef".toCharArray()
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = hexArray[v ushr 4]
            hexChars[i * 2 + 1] = hexArray[v and 0x0F]
        }
        return String(hexChars)
    }
}
