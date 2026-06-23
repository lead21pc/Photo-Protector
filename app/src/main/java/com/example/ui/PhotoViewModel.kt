package com.example.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PhotoEntity
import com.example.data.PhotoRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.PhotoVerificationWorker
import java.util.concurrent.TimeUnit

data class PendingPhoto(
    val uriString: String,
    val displayName: String
)

class PhotoViewModel(application: Application) : AndroidViewModel(application) {
    
    private val repository = PhotoRepository(application)

    init {
        scheduleVerificationTask()
    }

    private fun scheduleVerificationTask() {
        try {
            val workRequest = PeriodicWorkRequestBuilder<PhotoVerificationWorker>(
                15, TimeUnit.MINUTES
            ).build()
            
            WorkManager.getInstance(getApplication()).enqueueUniquePeriodicWork(
                "PhotoVerificationWork",
                ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        } catch (e: Exception) {
            Log.e("PhotoViewModel", "Failed to schedule WorkManager background task", e)
        }
    }

    fun runManualVerification() {
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Running background verification check on all photos..."
            try {
                repository.verifyAllPhotos()
                // Update selected photo if it's currently open
                _selectedPhotoDetail.value?.let { current ->
                    val refreshed = repository.getPhotoById(current.id)
                    if (refreshed != null) {
                        _selectedPhotoDetail.value = refreshed
                    }
                }
                _statusMessage.value = "Photo integrity periodic verification complete!"
            } catch (e: Exception) {
                _statusMessage.value = "Verification failed: ${e.message}"
            } finally {
                _isProcessing.value = false
            }
        }
    }

    fun verifySinglePhoto(photo: PhotoEntity) {
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Verifying \"${photo.displayName}\" backups..."
            try {
                val verifiedPhoto = repository.verifyPhoto(photo)
                if (_selectedPhotoDetail.value?.id == photo.id) {
                    _selectedPhotoDetail.value = verifiedPhoto
                }
                _statusMessage.value = "\"${photo.displayName}\" verification complete!"
            } catch (e: Exception) {
                _statusMessage.value = "Verification failed: ${e.message}"
            } finally {
                _isProcessing.value = false
            }
        }
    }

    // Room database flows
    val protectedPhotos: StateFlow<List<PhotoEntity>> = repository.allPhotos
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val recycleBinPhotos: StateFlow<List<PhotoEntity>> = repository.recycleBinPhotos
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val allAuditLogs: StateFlow<List<com.example.data.AuditLogEntity>> = repository.allAuditLogs
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private val _maintenanceResults = MutableStateFlow<Map<String, String>?>(null)
    val maintenanceResults: StateFlow<Map<String, String>?> = _maintenanceResults.asStateFlow()

    val requireSecondConfirmation = MutableStateFlow(false)

    // SAF Pending Photos
    private val _pendingPhotos = MutableStateFlow<List<PendingPhoto>>(emptyList())
    val pendingPhotos: StateFlow<List<PendingPhoto>> = _pendingPhotos.asStateFlow()

    // Processing state
    private val _isProcessing = MutableStateFlow(false)
    val isProcessing: StateFlow<Boolean> = _isProcessing.asStateFlow()

    // Selected photo for detail dialog
    private val _selectedPhotoDetail = MutableStateFlow<PhotoEntity?>(null)
    val selectedPhotoDetail: StateFlow<PhotoEntity?> = _selectedPhotoDetail.asStateFlow()

    // Toast/Status messages
    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    fun showPhotoDetail(photo: PhotoEntity) {
        _selectedPhotoDetail.value = photo
    }

    fun closePhotoDetail() {
        _selectedPhotoDetail.value = null
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    /**
     * Add multiple Uris from SAF document picker and resolve their display names
     */
    fun addPendingPhotos(uris: List<Uri>) {
        val currentPending = _pendingPhotos.value.toMutableList()
        
        for (uri in uris) {
            val uriStr = uri.toString()
            // Avoid duplicate additions in pending list
            if (currentPending.none { it.uriString == uriStr }) {
                val displayName = queryDisplayName(uri)
                currentPending.add(PendingPhoto(uriStr, displayName))
            }
        }
        _pendingPhotos.value = currentPending
    }

    fun removePendingPhoto(pendingPhoto: PendingPhoto) {
        _pendingPhotos.value = _pendingPhotos.value.filter { it.uriString != pendingPhoto.uriString }
    }

    fun clearPendingPhotos() {
        _pendingPhotos.value = emptyList()
    }

    /**
     * Process pending photos: copy to app folders, hash SHA-256, save in Room DB.
     */
    fun protectAllPending() {
        if (_pendingPhotos.value.isEmpty()) return

        viewModelScope.launch {
            _isProcessing.value = true
            val pendingList = _pendingPhotos.value
            var successCount = 0

            for (pending in pendingList) {
                val uri = Uri.parse(pending.uriString)
                val result = repository.protectPhoto(uri)
                if (result != null) {
                    successCount++
                }
            }

            _pendingPhotos.value = emptyList()
            _isProcessing.value = false
            _statusMessage.value = "Successfully protected $successCount photos!"
        }
    }

    fun deleteProtectedPhoto(photo: PhotoEntity) {
        viewModelScope.launch {
            repository.recyclePhoto(photo)
            _selectedPhotoDetail.value = null
            _statusMessage.value = "Moved \"${photo.displayName}\" to Recycle Bin"
        }
    }

    fun restoreFromRecycleBin(photo: PhotoEntity) {
        viewModelScope.launch {
            repository.restoreFromRecycleBin(photo)
            _statusMessage.value = "Restored \"${photo.displayName}\" to protected vault"
        }
    }

    fun permanentlyDeletePhoto(photo: PhotoEntity) {
        viewModelScope.launch {
            repository.deletePhoto(photo)
            _statusMessage.value = "\"${photo.displayName}\" permanently deleted"
        }
    }

    fun restoreProtectedPhoto(photo: PhotoEntity) {
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Restoring photo \"${photo.displayName}\" to MediaStore..."
            try {
                val restoredPhoto = repository.restorePhoto(photo)
                if (_selectedPhotoDetail.value?.id == photo.id) {
                    _selectedPhotoDetail.value = restoredPhoto
                }
                _statusMessage.value = "Successfully restored and verified \"${photo.displayName}\"!"
            } catch (e: Exception) {
                Log.e("PhotoViewModel", "Restore failed", e)
                _statusMessage.value = "Restore failed: ${e.message}"
            } finally {
                _isProcessing.value = false
            }
        }
    }

    fun exportDatabaseToJSON(onResult: (String?) -> Unit) {
        viewModelScope.launch {
            try {
                val json = repository.exportDatabaseJson()
                onResult(json)
            } catch (e: Exception) {
                Log.e("PhotoViewModel", "Failed to export JSON: ${e.message}")
                _statusMessage.value = "Export failed: ${e.message}"
                onResult(null)
            }
        }
    }

    fun importDatabaseFromJSON(jsonString: String, onComplete: () -> Unit) {
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Importing database JSON & running duplicate checks..."
            try {
                val stats = repository.importDatabaseJson(jsonString)
                val importedPhotos = stats["imported_photos"] ?: 0
                val skippedPhotos = stats["skipped_photos"] ?: 0
                val importedLogs = stats["imported_logs"] ?: 0
                _statusMessage.value = "Import successful! Imported $importedPhotos photos (skipped $skippedPhotos duplicates) and $importedLogs logs."
            } catch (e: Exception) {
                Log.e("PhotoViewModel", "Failed to import JSON: ${e.message}")
                _statusMessage.value = "Import failed: ${e.message}"
            } finally {
                _isProcessing.value = false
                onComplete()
            }
        }
    }

    fun triggerMaintenance() {
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Running complete maintenance diagnostics and repairs..."
            try {
                val results = repository.runMaintenance()
                _maintenanceResults.value = results
                _statusMessage.value = "Maintenance completed successfully!"
            } catch (e: Exception) {
                Log.e("PhotoViewModel", "Maintenance failed", e)
                _statusMessage.value = "Maintenance failed: ${e.message}"
            } finally {
                _isProcessing.value = false
            }
        }
    }

    fun clearMaintenanceResults() {
        _maintenanceResults.value = null
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = ""
        val context = getApplication<Application>()
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    name = cursor.getString(nameIndex) ?: ""
                }
            }
        } catch (e: Exception) {
            Log.e("PhotoViewModel", "Failed to query display name: ${e.message}")
        }

        if (name.isEmpty()) {
            name = uri.lastPathSegment ?: "photo_${System.currentTimeMillis()}"
        }
        return name
    }

    private val sharedPrefs = getApplication<Application>().getSharedPreferences("photo_protector_prefs", android.content.Context.MODE_PRIVATE)

    private val _securityPin = MutableStateFlow<String?>(sharedPrefs.getString("security_pin", null))
    val securityPin: StateFlow<String?> = _securityPin.asStateFlow()

    private val _isLocked = MutableStateFlow(!sharedPrefs.getString("security_pin", null).isNullOrEmpty())
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    fun setSecurityPin(pin: String?) {
        sharedPrefs.edit().putString("security_pin", pin).apply()
        _securityPin.value = pin
        _isLocked.value = !pin.isNullOrEmpty()
    }

    fun unlockVault(pin: String): Boolean {
        val saved = _securityPin.value
        return if (saved == pin) {
            _isLocked.value = false
            true
        } else {
            false
        }
    }

    fun lockVault() {
        if (!_securityPin.value.isNullOrEmpty()) {
            _isLocked.value = true
        }
    }

    private val _selectedPhotoIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedPhotoIds: StateFlow<Set<Long>> = _selectedPhotoIds.asStateFlow()

    fun toggleSelectPhoto(photoId: Long) {
        val current = _selectedPhotoIds.value
        _selectedPhotoIds.value = if (current.contains(photoId)) {
            current - photoId
        } else {
            current + photoId
        }
    }

    fun clearSelection() {
        _selectedPhotoIds.value = emptySet()
    }

    fun bulkRestoreSelected() {
        val ids = _selectedPhotoIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Starting bulk restoration of ${ids.size} photos..."
            var success = 0
            for (id in ids) {
                repository.getPhotoById(id)?.let { photo ->
                    try {
                        repository.restorePhoto(photo)
                        success++
                    } catch (e: Exception) {
                        Log.e("PhotoViewModel", "Bulk restore failed for ${photo.displayName}", e)
                    }
                }
            }
            _selectedPhotoIds.value = emptySet()
            _isProcessing.value = false
            _statusMessage.value = "Successfully restored $success of ${ids.size} photos!"
        }
    }

    fun bulkRecycleSelected() {
        val ids = _selectedPhotoIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Moving ${ids.size} photos to Recycle Bin..."
            var success = 0
            for (id in ids) {
                repository.getPhotoById(id)?.let { photo ->
                    try {
                        repository.recyclePhoto(photo)
                        success++
                    } catch (e: Exception) {
                        Log.e("PhotoViewModel", "Bulk recycle failed for ${photo.displayName}", e)
                    }
                }
            }
            _selectedPhotoIds.value = emptySet()
            _isProcessing.value = false
            _statusMessage.value = "Moved $success of ${ids.size} photos to Recycle Bin."
        }
    }

    fun bulkVerifySelected() {
        val ids = _selectedPhotoIds.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Verifying integrity of ${ids.size} selected photos..."
            var success = 0
            for (id in ids) {
                repository.getPhotoById(id)?.let { photo ->
                    try {
                        repository.verifyPhoto(photo)
                        success++
                    } catch (e: Exception) {
                        Log.e("PhotoViewModel", "Bulk verify failed for ${photo.displayName}", e)
                    }
                }
            }
            _selectedPhotoIds.value = emptySet()
            _isProcessing.value = false
            _statusMessage.value = "Verified $success of ${ids.size} selected photos."
        }
    }

    fun analyzeWithAI(photo: PhotoEntity) {
        viewModelScope.launch {
            _isProcessing.value = true
            _statusMessage.value = "Running cryptographic AI content analysis..."
            try {
                val updated = repository.analyzePhotoWithGemini(photo)
                if (_selectedPhotoDetail.value?.id == photo.id) {
                    _selectedPhotoDetail.value = updated
                }
                _statusMessage.value = "Successfully generated AI tags and classification!"
            } catch (e: Exception) {
                Log.e("PhotoViewModel", "AI analysis failed", e)
                _statusMessage.value = "AI analysis failed: ${e.message}"
            } finally {
                _isProcessing.value = false
            }
        }
    }
}
