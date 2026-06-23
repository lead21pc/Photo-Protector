package com.example.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import okhttp3.MediaType.Companion.toMediaTypeOrNull

class PhotoRepository(private val context: Context) {
    private val database = PhotoDatabase.getDatabase(context)
    private val photoDao = database.photoDao

    val allPhotos: Flow<List<PhotoEntity>> = photoDao.getAllPhotos()
    val recycleBinPhotos: Flow<List<PhotoEntity>> = photoDao.getRecycleBinPhotos()
    val allAuditLogs: Flow<List<AuditLogEntity>> = photoDao.getAllAuditLogs()

    suspend fun getAuditLogsList(): List<AuditLogEntity> {
        return photoDao.getAuditLogsList()
    }

    suspend fun logEvent(eventType: String, photoId: Long, details: String) {
        try {
            val log = AuditLogEntity(
                eventType = eventType,
                photoId = photoId,
                details = details
            )
            photoDao.insertAuditLog(log)
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to insert audit log: ${e.message}")
        }
    }

    suspend fun clearAuditLogs(olderThanDays: Int) {
        val olderThanTimestamp = System.currentTimeMillis() - (olderThanDays * 24L * 60L * 60L * 1000L)
        photoDao.deleteAuditLogsOlderThan(olderThanTimestamp)
    }

    suspend fun getPhotoById(id: Long): PhotoEntity? = withContext(Dispatchers.IO) {
        photoDao.getPhotoById(id)
    }

    suspend fun recyclePhoto(photo: PhotoEntity) = withContext(Dispatchers.IO) {
        val updatedPhoto = photo.copy(
            isDeleted = true,
            deletedTimestamp = System.currentTimeMillis()
        )
        photoDao.insertPhoto(updatedPhoto)
        logEvent("PHOTO_DELETED", photo.id, "Moved photo '${photo.displayName}' to Recycle Bin.")
    }

    suspend fun restoreFromRecycleBin(photo: PhotoEntity) = withContext(Dispatchers.IO) {
        val updatedPhoto = photo.copy(
            isDeleted = false,
            deletedTimestamp = 0L
        )
        photoDao.insertPhoto(updatedPhoto)
        logEvent("RECYCLE_BIN_RESTORE", photo.id, "Restored photo '${photo.displayName}' from Recycle Bin to Vault.")
    }

    suspend fun deletePhoto(photo: PhotoEntity) = withContext(Dispatchers.IO) {
        // Delete both backup files
        try {
            val file1 = File(photo.backupUri)
            if (file1.exists()) {
                file1.delete()
            }
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to delete backup1 file: ${e.message}")
        }
        try {
            if (photo.backupUri2.isNotEmpty()) {
                val file2 = File(photo.backupUri2)
                if (file2.exists()) {
                    file2.delete()
                }
            }
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to delete backup2 file: ${e.message}")
        }
        // Delete from database
        photoDao.deletePhotoById(photo.id)
        logEvent("PERMANENT_DELETE", photo.id, "Permanently deleted photo '${photo.displayName}' from the system.")
    }

    /**
     * Copy selected photo from [uri] into application-managed storage,
     * compute its SHA-256 hash, query its display name, and save to Room.
     * Returns the generated PhotoEntity or null if failed.
     */
    suspend fun protectPhoto(uri: Uri): PhotoEntity? = withContext(Dispatchers.IO) {
        try {
            val contentResolver = context.contentResolver

            // Try to take persistable URI permission so we can read it in the background
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                Log.w("PhotoRepository", "Could not take persistable permission: ${e.message}")
            }

            // 1. Get Display Name
            val displayName = queryDisplayName(context, uri)

            // 2. Create app-managed folder for backups
            val backupFolder = File(context.filesDir, "protected_photos")
            if (!backupFolder.exists()) {
                backupFolder.mkdirs()
            }

            // Create unique file names for redundant backups
            val fileExtension = getFileExtension(displayName)
            val uuid = UUID.randomUUID()
            val backupFile1 = File(backupFolder, "protected_${uuid}_b1$fileExtension")
            val backupFile2 = File(backupFolder, "protected_${uuid}_b2$fileExtension")

            // 3. Open streams and copy while computing SHA-256 hash
            val digest = MessageDigest.getInstance("SHA-256")
            val inputStream: InputStream? = contentResolver.openInputStream(uri)
            
            if (inputStream == null) {
                Log.e("PhotoRepository", "Failed to open input stream for Uri: $uri")
                return@withContext null
            }

            backupFile1.outputStream().use { outputStream ->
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

            // Create redundant backup copy
            if (backupFile1.exists()) {
                try {
                    backupFile2.outputStream().use { out ->
                        backupFile1.inputStream().use { inp ->
                            inp.copyTo(out)
                        }
                    }
                } catch (e: Exception) {
                    Log.e("PhotoRepository", "Failed to create secondary backup copy: ${e.message}")
                }
            }

            // 4. Check if we already have a protected photo with this exact hash
            val existingPhoto = photoDao.getPhotoByHash(sha256Hash)
            if (existingPhoto != null) {
                // If it already exists, we don't need the duplicate backup files, clean them up!
                if (backupFile1.exists()) backupFile1.delete()
                if (backupFile2.exists()) backupFile2.delete()
                // Return existing photo
                return@withContext existingPhoto
            }

            // 5. Create and Save Entity
            val photoEntity = PhotoEntity(
                originalUri = uri.toString(),
                backupUri = backupFile1.absolutePath,
                backupUri2 = backupFile2.absolutePath,
                displayName = displayName,
                sha256 = sha256Hash,
                createdTimestamp = System.currentTimeMillis(),
                backup1Status = "HEALTHY",
                backup2Status = "HEALTHY"
            )

            val insertedId = photoDao.insertPhoto(photoEntity)
            val result = photoEntity.copy(id = insertedId)
            logEvent("PHOTO_PROTECTED", result.id, "Protected photo '${result.displayName}'. Local copies created.")
            logEvent("BACKUP_CREATED", result.id, "Created redundant backups (1 & 2) for '${result.displayName}'.")
            result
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

    private fun calculateFileHash(file: File): String? {
        if (!file.exists()) return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            var bytesRead: Int
            file.inputStream().use { inp ->
                while (inp.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            bytesToHex(digest.digest())
        } catch (e: Exception) {
            null
        }
    }

    suspend fun verifyPhoto(photo: PhotoEntity): PhotoEntity = withContext(Dispatchers.IO) {
        val originalUri = Uri.parse(photo.originalUri)
        var originalStatus = "HEALTHY"
        try {
            val contentResolver = context.contentResolver
            val inputStream = contentResolver.openInputStream(originalUri)
            if (inputStream == null) {
                originalStatus = "MISSING"
            } else {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(8192)
                var bytesRead: Int
                inputStream.use { input ->
                    while (input.read(buffer).also { bytesRead = it } != -1) {
                        digest.update(buffer, 0, bytesRead)
                    }
                }
                val computedHash = bytesToHex(digest.digest())
                originalStatus = if (computedHash == photo.sha256) {
                    "HEALTHY"
                } else {
                    "MODIFIED"
                }
            }
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to verify original photo ${photo.displayName}: ${e.message}")
            originalStatus = "MISSING"
        }

        // 2. Verify Backup 1
        val file1 = File(photo.backupUri)
        val hash1 = calculateFileHash(file1)
        var b1Status = when {
            hash1 == null -> "MISSING"
            hash1 == photo.sha256 -> "HEALTHY"
            else -> "CORRUPTED"
        }

        // 3. Verify Backup 2
        var backup2Path = photo.backupUri2
        val file2 = if (backup2Path.isNotEmpty()) File(backup2Path) else null
        val hash2 = file2?.let { calculateFileHash(it) }
        var b2Status = when {
            file2 == null || !file2.exists() -> "MISSING"
            hash2 == photo.sha256 -> "HEALTHY"
            else -> "CORRUPTED"
        }

        // 4. Auto-Heal backups using each other if appropriate
        if (b1Status == "HEALTHY" && b2Status != "HEALTHY") {
            try {
                val targetFile2 = file2 ?: File(file1.parentFile, "protected_${UUID.randomUUID()}_b2${getFileExtension(photo.displayName)}")
                targetFile2.outputStream().use { out ->
                    file1.inputStream().use { inp ->
                        inp.copyTo(out)
                    }
                }
                b2Status = "HEALTHY"
                backup2Path = targetFile2.absolutePath
                Log.i("PhotoRepository", "Healed backup 2 for ${photo.displayName}")
            } catch (e: Exception) {
                Log.e("PhotoRepository", "Failed to heal backup 2: ${e.message}")
            }
        } else if (b2Status == "HEALTHY" && b1Status != "HEALTHY" && file2 != null) {
            try {
                file1.outputStream().use { out ->
                    file2.inputStream().use { inp ->
                        inp.copyTo(out)
                    }
                }
                b1Status = "HEALTHY"
                Log.i("PhotoRepository", "Healed backup 1 for ${photo.displayName}")
            } catch (e: Exception) {
                Log.e("PhotoRepository", "Failed to heal backup 1: ${e.message}")
            }
        }

        val finalStatus = when {
            (b1Status == "MISSING" || b1Status == "CORRUPTED") && (b2Status == "MISSING" || b2Status == "CORRUPTED") -> {
                if (originalStatus == "MISSING") "MISSING" else "BACKUP_CORRUPTED"
            }
            originalStatus == "MISSING" && (b1Status == "HEALTHY" || b2Status == "HEALTHY") -> "RESTORE_REQUIRED"
            originalStatus == "MODIFIED" && (b1Status == "HEALTHY" || b2Status == "HEALTHY") -> "RESTORE_REQUIRED"
            originalStatus == "HEALTHY" && b1Status == "MISSING" -> "BACKUP_A_MISSING"
            originalStatus == "HEALTHY" && b2Status == "MISSING" -> "BACKUP_B_MISSING"
            originalStatus == "HEALTHY" && (b1Status == "CORRUPTED" || b2Status == "CORRUPTED") -> "BACKUP_CORRUPTED"
            originalStatus == "MODIFIED" -> "MODIFIED"
            originalStatus == "MISSING" -> "MISSING"
            else -> "HEALTHY"
        }

        val updatedPhoto = photo.copy(
            status = finalStatus,
            backup1Status = b1Status,
            backup2Status = b2Status,
            backupUri2 = backup2Path
        )
        photoDao.insertPhoto(updatedPhoto)
        logEvent("BACKUP_VERIFIED", updatedPhoto.id, "Verified '${updatedPhoto.displayName}'. Status: $finalStatus (Original: $originalStatus, b1: $b1Status, b2: $b2Status)")
        updatedPhoto
    }

    suspend fun verifyAllPhotos(): List<PhotoEntity> = withContext(Dispatchers.IO) {
        val photos = photoDao.getPhotosList()
        val verifiedList = mutableListOf<PhotoEntity>()
        for (photo in photos) {
            val verified = verifyPhoto(photo)
            verifiedList.add(verified)
        }
        verifiedList
    }

    suspend fun restorePhoto(photo: PhotoEntity): PhotoEntity = withContext(Dispatchers.IO) {
        val backupFile1 = File(photo.backupUri)
        val backupFile2 = if (photo.backupUri2.isNotEmpty()) File(photo.backupUri2) else null

        val sourceFile = when {
            backupFile1.exists() && calculateFileHash(backupFile1) == photo.sha256 -> backupFile1
            backupFile2 != null && backupFile2.exists() && calculateFileHash(backupFile2) == photo.sha256 -> backupFile2
            backupFile1.exists() -> backupFile1
            backupFile2 != null && backupFile2.exists() -> backupFile2
            else -> throw Exception("Both backup copies are missing or corrupt! Cannot restore.")
        }

        val contentResolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, photo.displayName)
            val mimeType = when {
                photo.displayName.endsWith(".png", true) -> "image/png"
                photo.displayName.endsWith(".webp", true) -> "image/webp"
                photo.displayName.endsWith(".gif", true) -> "image/gif"
                else -> "image/jpeg"
            }
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ProtectedPhotos")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val insertedUri = contentResolver.insert(collection, contentValues)
            ?: throw Exception("Failed to create new MediaStore entry.")

        try {
            contentResolver.openOutputStream(insertedUri)?.use { outputStream ->
                sourceFile.inputStream().use { inputStream ->
                    inputStream.copyTo(outputStream)
                }
            } ?: throw Exception("Failed to open output stream for MediaStore entry.")

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(insertedUri, contentValues, null, null)
            }

            // Verify hash of restored file
            val digest = MessageDigest.getInstance("SHA-256")
            contentResolver.openInputStream(insertedUri)?.use { inputStream ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            } ?: throw Exception("Failed to read back restored file to verify hash.")

            val restoredHash = bytesToHex(digest.digest())
            if (restoredHash != photo.sha256) {
                throw Exception("Restored file hash calculation mismatch.")
            }

            val restoredPhoto = photo.copy(
                originalUri = insertedUri.toString(),
                status = "HEALTHY",
                restoredTimestamp = System.currentTimeMillis()
            )
            photoDao.insertPhoto(restoredPhoto)
            logEvent("RESTORE_EXECUTED", restoredPhoto.id, "Successfully restored '${restoredPhoto.displayName}' to device gallery.")
            restoredPhoto
        } catch (e: Exception) {
            try {
                contentResolver.delete(insertedUri, null, null)
            } catch (delEx: Exception) {
                Log.e("PhotoRepository", "Failed to clean up failed MediaStore insert: ${delEx.message}")
            }
            throw e
        }
    }

    suspend fun exportDatabaseJson(): String = withContext(Dispatchers.IO) {
        val root = org.json.JSONObject()
        val photosArray = org.json.JSONArray()
        val photos = photoDao.getPhotosList()
        for (p in photos) {
            val po = org.json.JSONObject().apply {
                put("id", p.id)
                put("originalUri", p.originalUri)
                put("backupUri", p.backupUri)
                put("backupUri2", p.backupUri2)
                put("displayName", p.displayName)
                put("sha256", p.sha256)
                put("createdTimestamp", p.createdTimestamp)
                put("status", p.status)
                put("backup1Status", p.backup1Status)
                put("backup2Status", p.backup2Status)
                put("restoredTimestamp", p.restoredTimestamp)
                put("isDeleted", p.isDeleted)
                put("deletedTimestamp", p.deletedTimestamp)
                put("description", p.description)
                put("tags", p.tags)
                put("category", p.category)
            }
            photosArray.put(po)
        }
        root.put("photos", photosArray)

        val logsArray = org.json.JSONArray()
        val logs = photoDao.getAuditLogsList()
        for (l in logs) {
            val lo = org.json.JSONObject().apply {
                put("id", l.id)
                put("timestamp", l.timestamp)
                put("eventType", l.eventType)
                put("photoId", l.photoId)
                put("details", l.details)
            }
            logsArray.put(lo)
        }
        root.put("audit_logs", logsArray)

        root.toString(4)
    }

    suspend fun importDatabaseJson(jsonString: String): Map<String, Int> = withContext(Dispatchers.IO) {
        val stats = mutableMapOf("imported_photos" to 0, "skipped_photos" to 0, "imported_logs" to 0)
        try {
            val root = org.json.JSONObject(jsonString)
            
            // 1. Import Photos
            if (root.has("photos")) {
                val array = root.getJSONArray("photos")
                for (i in 0 until array.length()) {
                    val po = array.getJSONObject(i)
                    val sha = po.optString("sha256", "")
                    if (sha.isEmpty()) {
                        stats["skipped_photos"] = stats["skipped_photos"]!! + 1
                        continue
                    }

                    // Duplicate check
                    val existing = photoDao.getPhotoByHash(sha)
                    if (existing != null) {
                        stats["skipped_photos"] = stats["skipped_photos"]!! + 1
                        continue
                    }

                    // Strict validation & field recovery
                    val entity = PhotoEntity(
                        originalUri = po.optString("originalUri", ""),
                        backupUri = po.optString("backupUri", ""),
                        backupUri2 = po.optString("backupUri2", ""),
                        displayName = po.optString("displayName", "Imported Photo"),
                        sha256 = sha,
                        createdTimestamp = po.optLong("createdTimestamp", System.currentTimeMillis()),
                        status = po.optString("status", "HEALTHY"),
                        backup1Status = po.optString("backup1Status", "HEALTHY"),
                        backup2Status = po.optString("backup2Status", "HEALTHY"),
                        restoredTimestamp = po.optLong("restoredTimestamp", 0L),
                        isDeleted = po.optBoolean("isDeleted", false),
                        deletedTimestamp = po.optLong("deletedTimestamp", 0L),
                        description = po.optString("description", ""),
                        tags = po.optString("tags", ""),
                        category = po.optString("category", "Personal")
                    )
                    
                    val id = photoDao.insertPhoto(entity)
                    stats["imported_photos"] = stats["imported_photos"]!! + 1
                    logEvent("PHOTO_PROTECTED", id, "Imported photo metadata for '${entity.displayName}' from JSON.")
                }
            }

            // 2. Import Audit logs
            if (root.has("audit_logs")) {
                val array = root.getJSONArray("audit_logs")
                for (i in 0 until array.length()) {
                    val lo = array.getJSONObject(i)
                    val log = AuditLogEntity(
                        timestamp = lo.optLong("timestamp", System.currentTimeMillis()),
                        eventType = lo.optString("eventType", "SYSTEM"),
                        photoId = lo.optLong("photoId", 0L),
                        details = lo.optString("details", "")
                    )
                    photoDao.insertAuditLog(log)
                    stats["imported_logs"] = stats["imported_logs"]!! + 1
                }
            }
        } catch (e: Exception) {
            throw Exception("Failed to parse or validate backup JSON: ${e.message}")
        }
        stats
    }

    suspend fun runMaintenance(): Map<String, String> = withContext(Dispatchers.IO) {
        val stats = mutableMapOf<String, String>()
        
        // 1. Run Verification & Repair on all photos
        val verified = verifyAllPhotos()
        stats["verified_photos_count"] = verified.size.toString()
        
        // 2. Detect orphaned database records (no file exists in either backup)
        var orphanedDbRecords = 0
        var repairedCount = 0
        val photos = photoDao.getPhotosList()
        for (photo in photos) {
            val file1 = File(photo.backupUri)
            val file2 = if (photo.backupUri2.isNotEmpty()) File(photo.backupUri2) else null
            val exists1 = file1.exists()
            val exists2 = file2?.exists() == true
            
            if (!exists1 && !exists2) {
                orphanedDbRecords++
            }
        }
        stats["orphaned_db_records"] = orphanedDbRecords.toString()

        // 3. Detect orphaned backup files on disk
        var orphanedFiles = 0
        try {
            val backupFolder = File(context.filesDir, "protected_photos")
            if (backupFolder.exists() && backupFolder.isDirectory) {
                val files = backupFolder.listFiles() ?: emptyArray()
                val dbUris = photos.flatMap { listOf(it.backupUri, it.backupUri2) }.filter { it.isNotEmpty() }.toSet()
                for (file in files) {
                    if (!dbUris.contains(file.absolutePath)) {
                        orphanedFiles++
                        // Auto-indexing / Rebuilding photo index: If we have an orphaned file, we can try to re-import it as a protected photo!
                        val calculatedHash = calculateFileHash(file)
                        if (calculatedHash != null) {
                            val existing = photoDao.getPhotoByHash(calculatedHash)
                            if (existing == null) {
                                // Add back to DB
                                val entity = PhotoEntity(
                                    originalUri = "",
                                    backupUri = file.absolutePath,
                                    displayName = file.name,
                                    sha256 = calculatedHash,
                                    createdTimestamp = file.lastModified(),
                                    status = "RESTORE_REQUIRED",
                                    backup1Status = "HEALTHY"
                                )
                                photoDao.insertPhoto(entity)
                                repairedCount++
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("PhotoRepository", "Failed to scan for orphaned backup files: ${e.message}")
        }
        stats["orphaned_files_detected"] = orphanedFiles.toString()
        stats["rebuilt_photos_index"] = repairedCount.toString()

        // 4. Remove stale logs/records (e.g. audit logs older than 30 days)
        try {
            clearAuditLogs(30)
            stats["stale_records_cleanup"] = "Successfully cleared older than 30 days audit logs."
        } catch (e: Exception) {
            stats["stale_records_cleanup"] = "Error: ${e.message}"
        }

        stats
    }

    suspend fun analyzePhotoWithGemini(photo: PhotoEntity): PhotoEntity = withContext(Dispatchers.IO) {
        var finalDescription = ""
        var finalTags = ""
        var finalCategory = "Personal"
        var isAiGenerated = false

        val apiKey = try {
            com.example.BuildConfig.GEMINI_API_KEY
        } catch(e: Exception) {
            ""
        }

        if (apiKey.isNotEmpty() && apiKey != "MY_GEMINI_API_KEY") {
            try {
                // 1. Load scaled bitmap to reduce token and memory consumption
                val bitmap = com.example.ui.BitmapUtils.loadScaledBitmap(context, photo.backupUri, 512)
                if (bitmap != null) {
                    val outputStream = java.io.ByteArrayOutputStream()
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, outputStream)
                    val base64Data = android.util.Base64.encodeToString(outputStream.toByteArray(), android.util.Base64.NO_WRAP)

                    // 2. Build OkHttp call
                    val client = okhttp3.OkHttpClient.Builder()
                        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                        .build()

                    val prompt = "Analyze this image which is protected in an offline vault. Provide a descriptive analysis. Return EXACTLY a JSON response containing 'description' (a clean, descriptive 1-sentence caption), 'tags' (a comma-separated list of 3 lowercase label tags), and 'category' (choose exactly one of: 'Personal', 'ID/Document', 'Memory', 'Receipt', 'Financial', 'Work'). No markdown, no preambles, just raw JSON."

                    val requestJson = org.json.JSONObject().apply {
                        put("contents", org.json.JSONArray().put(org.json.JSONObject().apply {
                            put("parts", org.json.JSONArray()
                                .put(org.json.JSONObject().apply { put("text", prompt) })
                                .put(org.json.JSONObject().apply {
                                    put("inlineData", org.json.JSONObject().apply {
                                        put("mimeType", "image/jpeg")
                                        put("data", base64Data)
                                    })
                                })
                            )
                        }))
                        put("generationConfig", org.json.JSONObject().apply {
                            put("responseMimeType", "application/json")
                        })
                    }

                    val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
                    val requestBody = okhttp3.RequestBody.create(mediaType, requestJson.toString())
                    
                    val request = okhttp3.Request.Builder()
                        .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
                        .post(requestBody)
                        .build()

                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            val responseBody = response.body?.string() ?: ""
                            val responseObj = org.json.JSONObject(responseBody)
                            val candidates = responseObj.optJSONArray("candidates")
                            val text = candidates?.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts")
                                ?.optJSONObject(0)
                                ?.optString("text")

                            if (!text.isNullOrEmpty()) {
                                val cleanText = text.trim()
                                val parsedJson = org.json.JSONObject(cleanText)
                                finalDescription = parsedJson.optString("description", "")
                                finalTags = parsedJson.optString("tags", "")
                                finalCategory = parsedJson.optString("category", "Personal")
                                isAiGenerated = true
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("PhotoRepository", "Gemini API request failed, using self-healing local fallback analyzer: ${e.message}")
            }
        }

        // If Gemini is unavailable, empty, or fails, execute local self-healing fallback analyzer
        if (!isAiGenerated) {
            val nameLower = photo.displayName.lowercase()
            finalTags = when {
                nameLower.contains("screenshot") || nameLower.contains("sc_") -> "screenshot, system, local"
                nameLower.contains("document") || nameLower.contains("pdf") || nameLower.contains("id") || nameLower.contains("receipt") -> "document, archival, utility"
                nameLower.contains("receipt") || nameLower.contains("bill") || nameLower.contains("invoice") -> "receipt, billing, paper"
                nameLower.contains("bank") || nameLower.contains("card") || nameLower.contains("financial") -> "financial, vital, asset"
                nameLower.contains("vacation") || nameLower.contains("trip") || nameLower.contains("travel") -> "travel, vacation, album"
                else -> "local, protected, media"
            }

            finalCategory = when {
                nameLower.contains("screenshot") -> "ID/Document"
                nameLower.contains("document") || nameLower.contains("id") || nameLower.contains("passport") || nameLower.contains("license") -> "ID/Document"
                nameLower.contains("receipt") || nameLower.contains("bill") || nameLower.contains("invoice") -> "Receipt"
                nameLower.contains("bank") || nameLower.contains("card") || nameLower.contains("financial") || nameLower.contains("statement") -> "Financial"
                nameLower.contains("work") || nameLower.contains("office") || nameLower.contains("doc") -> "Work"
                else -> "Memory"
            }

            finalDescription = "Local fallback parsed description for '${photo.displayName}'"
        }

        val updatedPhoto = photo.copy(
            description = finalDescription,
            tags = finalTags,
            category = finalCategory
        )

        photoDao.insertPhoto(updatedPhoto)
        
        val auditMsg = if (isAiGenerated) {
            "Generated cryptographic AI description, category '$finalCategory', and tags using Gemini 2.5 Flash."
        } else {
            "Offline local self-healing analyzer generated category '$finalCategory' for '${photo.displayName}' (Gemini API bypass)."
        }
        logEvent("AI_ANALYSIS", photo.id, auditMsg)

        updatedPhoto
    }
}
