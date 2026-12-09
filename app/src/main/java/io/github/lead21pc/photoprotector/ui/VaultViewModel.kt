package io.github.lead21pc.photoprotector.ui

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.work.WorkInfo
import io.github.lead21pc.photoprotector.data.OriginalChecker
import io.github.lead21pc.photoprotector.data.PhotoRepository
import io.github.lead21pc.photoprotector.data.ProtectedPhotoEntity
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultStorage
import io.github.lead21pc.photoprotector.worker.ProtectPhotoWorker
import io.github.lead21pc.photoprotector.worker.RestorePhotoWorker
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ProtectPhase {
    IDLE,
    READING_SELECTION,
    READY,
    SUBMITTING,
    QUEUED,
    COPYING,
    SUCCEEDED,
    FAILED
}

data class ProtectUiState(
    val selectedUri: String? = null,
    val displayName: String? = null,
    val phase: ProtectPhase = ProtectPhase.IDLE,
    val message: String? = null
) {
    val isBusy: Boolean
        get() = phase in setOf(
            ProtectPhase.READING_SELECTION,
            ProtectPhase.SUBMITTING,
            ProtectPhase.QUEUED,
            ProtectPhase.COPYING
        )
    val canProtect: Boolean
        get() = selectedUri != null && !isBusy && phase != ProtectPhase.SUCCEEDED
}

data class VaultItemUi(
    val entity: ProtectedPhotoEntity,
    val quickStatus: VaultStorage.QuickCheckStatus,
    val deepIntegrity: VaultStorage.VaultIntegrity? = null,
    val originalStatus: OriginalChecker.OriginalStatus = OriginalChecker.OriginalStatus.UNCHECKED,
    val isRestoring: Boolean = false
)

data class VaultListUiState(
    val items: List<VaultItemUi> = emptyList(),
    val isCheckingOriginals: Boolean = false,
    val deepVerifyProgress: Pair<Int, Int>? = null,
    val noticeMessage: String? = null,
    val noticeIsError: Boolean = false,
    val recoveryBannerCount: Int = 0
)

class VaultViewModel(
    private val repository: PhotoRepository,
    private val savedState: SavedStateHandle,
    recoverySummaryFlow: StateFlow<VaultCoordinator.RecoverySummary?> = MutableStateFlow(null),
    private val onDismissRecovery: () -> Unit = {}
) : ViewModel() {

    private val _protection = MutableStateFlow(
        ProtectUiState(
            selectedUri = savedState[KEY_SELECTED_URI],
            displayName = savedState[KEY_SELECTED_NAME],
            phase = if (savedState.get<String>(KEY_SELECTED_URI) == null) ProtectPhase.IDLE else ProtectPhase.READY
        )
    )
    val protection: StateFlow<ProtectUiState> = _protection.asStateFlow()

    private val quickChecks = MutableStateFlow<Map<Long, VaultStorage.QuickCheckStatus>>(emptyMap())
    private val deepIntegrities = MutableStateFlow<Map<Long, VaultStorage.VaultIntegrity>>(emptyMap())
    private val originalStatuses = MutableStateFlow<Map<Long, OriginalChecker.OriginalStatus>>(emptyMap())
    private val restoringPhotoIds = MutableStateFlow<Set<Long>>(emptySet())
    private val isCheckingOriginals = MutableStateFlow(false)
    private val deepVerifyProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    private val noticeState = MutableStateFlow<Pair<String, Boolean>?>(null)

    private var latestEntities: List<ProtectedPhotoEntity> = emptyList()
    private var lastOriginalCheckAtMs: Long = 0L
    private var originalCheckJob: Job? = null
    private var deepVerifyJob: Job? = null

    val vaultState: StateFlow<VaultListUiState> = combine(
        repository.observeAll(),
        quickChecks,
        deepIntegrities,
        originalStatuses,
        restoringPhotoIds,
        isCheckingOriginals,
        deepVerifyProgress,
        noticeState,
        recoverySummaryFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val photos = values[0] as List<ProtectedPhotoEntity>
        @Suppress("UNCHECKED_CAST")
        val quick = values[1] as Map<Long, VaultStorage.QuickCheckStatus>
        @Suppress("UNCHECKED_CAST")
        val deep = values[2] as Map<Long, VaultStorage.VaultIntegrity>
        @Suppress("UNCHECKED_CAST")
        val originals = values[3] as Map<Long, OriginalChecker.OriginalStatus>
        @Suppress("UNCHECKED_CAST")
        val restoring = values[4] as Set<Long>
        val checkingOrig = values[5] as Boolean
        @Suppress("UNCHECKED_CAST")
        val verifyProg = values[6] as Pair<Int, Int>?
        @Suppress("UNCHECKED_CAST")
        val notice = values[7] as Pair<String, Boolean>?
        val recovery = values[8] as VaultCoordinator.RecoverySummary?

        val items = photos.map { entity ->
            VaultItemUi(
                entity = entity,
                quickStatus = quick[entity.id] ?: repository.quickCheck(entity),
                deepIntegrity = deep[entity.id],
                originalStatus = originals[entity.id] ?: OriginalChecker.OriginalStatus.UNCHECKED,
                isRestoring = entity.id in restoring
            )
        }
        VaultListUiState(
            items = items,
            isCheckingOriginals = checkingOrig,
            deepVerifyProgress = verifyProg,
            noticeMessage = notice?.first,
            noticeIsError = notice?.second ?: false,
            recoveryBannerCount = recovery?.recoveredCount ?: 0
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000L),
        initialValue = VaultListUiState()
    )

    init {
        viewModelScope.launch {
            repository.observeAll()
                .distinctUntilChanged { old, new ->
                    old.map { Triple(it.id, it.vaultFileName, it.sizeBytes) } ==
                        new.map { Triple(it.id, it.vaultFileName, it.sizeBytes) }
                }
                .collect { photos ->
                    latestEntities = photos
                    refreshQuickChecks(photos)
                    val missingStatusPhotos = photos.filter { it.id !in originalStatuses.value }
                    if (missingStatusPhotos.isNotEmpty()) {
                        launchOriginalChecks(missingStatusPhotos)
                    }
                }
        }

        val pendingProtectWorkId = savedState.get<String>(KEY_PROTECT_WORK_ID)
        if (pendingProtectWorkId != null) {
            observeProtectWork(UUID.fromString(pendingProtectWorkId))
        }

        val savedRestoreEntries = savedState.get<ArrayList<String>>(KEY_RESTORE_WORKS).orEmpty()
        for (entry in savedRestoreEntries) {
            val parts = entry.split(':', limit = 2)
            val photoId = parts.getOrNull(0)?.toLongOrNull()
            val workId = runCatching { UUID.fromString(parts.getOrNull(1)) }.getOrNull()
            if (photoId != null && workId != null) {
                observeRestoreWork(photoId, workId)
            }
        }
    }

    fun onForeground() {
        val current = latestEntities
        if (current.isEmpty()) return
        refreshQuickChecks(current)
        val now = System.currentTimeMillis()
        // Do not re-run checks immediately on configuration change / screen rotation.
        if (now - lastOriginalCheckAtMs > FOREGROUND_COOLDOWN_MS) {
            launchOriginalChecks(current)
        }
    }

    fun recheckOriginals() {
        val current = latestEntities
        refreshQuickChecks(current)
        if (current.isNotEmpty()) {
            launchOriginalChecks(current)
        }
    }

    fun runDeepVerifyAll() {
        val current = latestEntities
        if (current.isEmpty() || deepVerifyJob?.isActive == true) return
        deepVerifyJob = viewModelScope.launch {
            deepVerifyProgress.value = 0 to current.size
            try {
                repository.deepVerifyAll(current).collect { progress ->
                    deepVerifyProgress.value = progress.completed to progress.total
                    val id = progress.latestPhotoId
                    val integrity = progress.latestIntegrity
                    if (id != null && integrity != null) {
                        deepIntegrities.value = deepIntegrities.value + (id to integrity)
                    }
                }
                val invalid = deepIntegrities.value.values.count { it != VaultStorage.VaultIntegrity.VERIFIED }
                if (invalid == 0) {
                    noticeState.value = "Đã xác minh SHA-256 cho toàn bộ ${current.size} bản sao: tất cả nguyên vẹn." to false
                } else {
                    noticeState.value = "Phát hiện $invalid bản sao có vấn đề khi xác minh SHA-256." to true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                noticeState.value = "Không thể hoàn tất kiểm tra SHA-256. Vui lòng thử lại." to true
            } finally {
                deepVerifyProgress.value = null
            }
        }
    }

    fun onPhotoPicked(uri: Uri?) {
        if (uri == null || _protection.value.isBusy) return
        savedState[KEY_SELECTED_URI] = null
        savedState[KEY_SELECTED_NAME] = null
        _protection.value = ProtectUiState(phase = ProtectPhase.READING_SELECTION, message = "Đang đọc thông tin ảnh…")
        viewModelScope.launch {
            try {
                val name = repository.readDisplayName(uri)
                savedState[KEY_SELECTED_URI] = uri.toString()
                savedState[KEY_SELECTED_NAME] = name
                _protection.value = ProtectUiState(uri.toString(), name, ProtectPhase.READY)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failProtect(selectionErrorMessage(failure))
            }
        }
    }

    fun onPickerUnavailable() {
        if (!_protection.value.isBusy) {
            failProtect("Không mở được bộ chọn ảnh trên thiết bị này.")
        }
    }

    fun protectSelectedPhoto() {
        val current = _protection.value
        if (!current.canProtect) return
        val uriString = current.selectedUri ?: return

        _protection.value = current.copy(phase = ProtectPhase.SUBMITTING, message = "Đang chuẩn bị bảo vệ…")
        viewModelScope.launch {
            try {
                val workId = repository.enqueueProtect(Uri.parse(uriString))
                savedState[KEY_PROTECT_WORK_ID] = workId.toString()
                observeProtectWork(workId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failProtect(selectionErrorMessage(failure))
            }
        }
    }

    fun restorePhoto(photoId: Long) {
        if (photoId in restoringPhotoIds.value) return
        restoringPhotoIds.value = restoringPhotoIds.value + photoId
        viewModelScope.launch {
            try {
                val workId = repository.enqueueRestore(photoId)
                addSavedRestoreWork(photoId, workId)
                observeRestoreWork(photoId, workId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                restoringPhotoIds.value = restoringPhotoIds.value - photoId
                noticeState.value = "Không thể bắt đầu khôi phục ảnh. Vui lòng thử lại." to true
            }
        }
    }

    fun dismissNotice() {
        noticeState.value = null
    }

    fun dismissRecoveryBanner() {
        onDismissRecovery()
    }

    private fun refreshQuickChecks(photos: List<ProtectedPhotoEntity>) {
        quickChecks.value = photos.associate { it.id to repository.quickCheck(it) }
    }

    private fun launchOriginalChecks(photos: List<ProtectedPhotoEntity>) {
        originalCheckJob?.cancel()
        lastOriginalCheckAtMs = System.currentTimeMillis()
        originalCheckJob = viewModelScope.launch {
            isCheckingOriginals.value = true
            try {
                repository.checkOriginals(photos).collect { update ->
                    originalStatuses.value = originalStatuses.value + (update.photoId to update.status)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Individual item errors already map to INACCESSIBLE.
            } finally {
                isCheckingOriginals.value = false
            }
        }
    }

    private fun observeProtectWork(workId: UUID) {
        viewModelScope.launch {
            try {
                repository.observeWork(workId).first { info ->
                    when (info?.state) {
                        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                            _protection.value = _protection.value.copy(
                                phase = ProtectPhase.QUEUED,
                                message = "Đang chờ sao chép vào kho…"
                            )
                        }
                        WorkInfo.State.RUNNING -> {
                            _protection.value = _protection.value.copy(
                                phase = ProtectPhase.COPYING,
                                message = "Đang sao chép và xác minh SHA-256…"
                            )
                        }
                        WorkInfo.State.SUCCEEDED -> {
                            savedState[KEY_PROTECT_WORK_ID] = null
                            val photoId = info.outputData.getLong(ProtectPhotoWorker.KEY_PHOTO_ID, 0L)
                            val alreadyProtected = info.outputData.getBoolean(ProtectPhotoWorker.KEY_ALREADY_PROTECTED, false)
                            if (photoId <= 0L) {
                                failProtect("Quá trình bảo vệ kết thúc nhưng chưa xác nhận được bản sao. Hãy kiểm tra danh sách.")
                            } else {
                                _protection.value = _protection.value.copy(
                                    phase = ProtectPhase.SUCCEEDED,
                                    message = if (alreadyProtected) {
                                        "Ảnh này đã có bản sao hợp lệ trong kho. Không tạo thêm bản trùng."
                                    } else {
                                        "Đã bảo vệ ảnh thành công. Ảnh gốc được giữ nguyên."
                                    }
                                )
                            }
                        }
                        WorkInfo.State.FAILED -> {
                            val code = info.outputData.getString(ProtectPhotoWorker.KEY_ERROR_CODE)
                            failProtect(protectWorkerErrorMessage(code))
                        }
                        WorkInfo.State.CANCELLED -> {
                            failProtect("Thao tác bảo vệ đã bị huỷ.")
                        }
                        null -> {
                            failProtect("Không tìm thấy tác vụ bảo vệ. Vui lòng kiểm tra lại danh sách.")
                        }
                    }
                    info == null || info.state.isFinished
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failProtect(selectionErrorMessage(failure))
            }
        }
    }

    private fun observeRestoreWork(photoId: Long, workId: UUID) {
        restoringPhotoIds.value = restoringPhotoIds.value + photoId
        viewModelScope.launch {
            try {
                repository.observeWork(workId).first { info ->
                    val finished = info == null || info.state.isFinished
                    if (finished) {
                        restoringPhotoIds.value = restoringPhotoIds.value - photoId
                        removeSavedRestoreWork(photoId)
                        when (info?.state) {
                            WorkInfo.State.SUCCEEDED -> {
                                noticeState.value = "Đã khôi phục ảnh vào thư mục Pictures/ProtectedPhotos và xác minh nguyên vẹn." to false
                            }
                            WorkInfo.State.FAILED -> {
                                val code = info.outputData.getString(RestorePhotoWorker.KEY_ERROR_CODE)
                                noticeState.value = restoreErrorMessage(code) to true
                            }
                            WorkInfo.State.CANCELLED -> {
                                noticeState.value = "Thao tác khôi phục đã bị huỷ." to true
                            }
                            else -> {
                                noticeState.value = "Không rõ kết quả khôi phục. Hãy kiểm tra lại thư viện ảnh." to true
                            }
                        }
                    }
                    finished
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                restoringPhotoIds.value = restoringPhotoIds.value - photoId
                removeSavedRestoreWork(photoId)
                noticeState.value = "Không thể theo dõi tiến trình khôi phục." to true
            }
        }
    }

    private fun failProtect(message: String) {
        savedState[KEY_PROTECT_WORK_ID] = null
        _protection.value = _protection.value.copy(phase = ProtectPhase.FAILED, message = message)
    }

    private fun addSavedRestoreWork(photoId: Long, workId: UUID) {
        val current = savedState.get<ArrayList<String>>(KEY_RESTORE_WORKS).orEmpty()
            .filterNot { it.startsWith("$photoId:") }
        savedState[KEY_RESTORE_WORKS] = ArrayList(current + "$photoId:$workId")
    }

    private fun removeSavedRestoreWork(photoId: Long) {
        val current = savedState.get<ArrayList<String>>(KEY_RESTORE_WORKS).orEmpty()
            .filterNot { it.startsWith("$photoId:") }
        savedState[KEY_RESTORE_WORKS] = ArrayList(current)
    }

    companion object {
        private const val FOREGROUND_COOLDOWN_MS = 3_000L
        private const val KEY_SELECTED_URI = "selected_uri"
        private const val KEY_SELECTED_NAME = "selected_name"
        private const val KEY_PROTECT_WORK_ID = "protect_work_id"
        private const val KEY_RESTORE_WORKS = "restore_works"

        private fun selectionErrorMessage(failure: Exception): String = when (failure) {
            is SecurityException -> "Không có quyền đọc ảnh này. Vui lòng chọn lại ảnh từ bộ nhớ thiết bị."
            is IOException -> "Không đọc được tệp ảnh hoặc kho lưu trữ. Vui lòng thử lại."
            is IllegalArgumentException -> "Nguồn ảnh không được hỗ trợ."
            else -> "Không thể chuẩn bị bảo vệ ảnh. Vui lòng thử lại."
        }

        private fun protectWorkerErrorMessage(code: String?): String = when (code) {
            "ACCESS_DENIED" -> "Quyền đọc ảnh đã bị từ chối hoặc thu hồi. Vui lòng chọn lại ảnh."
            "FILE_UNAVAILABLE", "PROVIDER_ERROR", "INVALID_INPUT" -> "Không thể mở tệp ảnh đã chọn."
            "EMPTY_SOURCE" -> "Tệp đã chọn bị rỗng (0 byte)."
            "INTEGRITY_ERROR" -> "Không thể xác minh toàn vẹn bản sao. Bản sao cũ (nếu có) vẫn được giữ nguyên."
            "DATABASE_ERROR" -> "Không thể lưu thông tin vào cơ sở dữ liệu. Vui lòng thử lại."
            "IO_ERROR" -> "Lỗi đọc/ghi tệp. Kiểm tra dung lượng trống rồi thử lại."
            else -> "Bảo vệ ảnh thất bại. Vui lòng thử lại."
        }

        private fun restoreErrorMessage(code: String?): String = when (code) {
            "VAULT_INVALID" -> "Bản sao trong kho bị thiếu hoặc hỏng hash — không thể khôi phục ảnh lỗi."
            "RESTORE_VERIFY_FAILED" -> "Ảnh xuất ra thư viện không khớp SHA-256 nên đã bị huỷ để tránh ảnh hỏng."
            "ACCESS_DENIED" -> "Hệ thống từ chối quyền ghi vào thư viện ảnh."
            "RECORD_NOT_FOUND" -> "Không tìm thấy thông tin ảnh trong cơ sở dữ liệu."
            else -> "Khôi phục thất bại. Kiểm tra bộ nhớ trống rồi thử lại."
        }

        fun factory(
            repository: PhotoRepository,
            recoverySummaryFlow: StateFlow<VaultCoordinator.RecoverySummary?>,
            onDismissRecovery: () -> Unit
        ) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                VaultViewModel(
                    repository = repository,
                    savedState = extras.createSavedStateHandle(),
                    recoverySummaryFlow = recoverySummaryFlow,
                    onDismissRecovery = onDismissRecovery
                ) as T
        }
    }
}
