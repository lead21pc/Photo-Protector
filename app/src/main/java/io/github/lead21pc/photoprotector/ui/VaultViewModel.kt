package io.github.lead21pc.photoprotector.ui

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.work.WorkInfo
import io.github.lead21pc.photoprotector.R
import io.github.lead21pc.photoprotector.data.OriginalChecker
import io.github.lead21pc.photoprotector.data.PhotoRepository
import io.github.lead21pc.photoprotector.data.ProtectedPhotoEntity
import io.github.lead21pc.photoprotector.storage.VaultCoordinator
import io.github.lead21pc.photoprotector.storage.VaultSidecar
import io.github.lead21pc.photoprotector.storage.VaultStorage
import io.github.lead21pc.photoprotector.worker.ExportVaultWorker
import io.github.lead21pc.photoprotector.worker.ProtectPhotoWorker
import io.github.lead21pc.photoprotector.worker.RestorePhotoWorker
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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
    RUNNING,
    SUCCEEDED,
    FAILED
}

data class SelectedPhoto(
    val uri: String,
    val displayName: String
)

data class ProtectUiState(
    val selectedPhotos: List<SelectedPhoto> = emptyList(),
    val completedCount: Int = 0,
    val totalCount: Int = 0,
    val phase: ProtectPhase = ProtectPhase.IDLE,
    val message: UiText? = null
) {
    val isBusy: Boolean
        get() = phase in setOf(
            ProtectPhase.READING_SELECTION,
            ProtectPhase.SUBMITTING,
            ProtectPhase.RUNNING
        )
    val canProtect: Boolean
        get() = selectedPhotos.isNotEmpty() && !isBusy && phase != ProtectPhase.SUCCEEDED
}

data class VaultItemUi(
    val entity: ProtectedPhotoEntity,
    val quickStatus: VaultStorage.QuickCheckStatus,
    val deepIntegrity: VaultStorage.VaultIntegrity? = null,
    val originalStatus: OriginalChecker.OriginalStatus = OriginalChecker.OriginalStatus.UNCHECKED,
    val isRestoring: Boolean = false
)

data class NoticeMessage(
    val text: UiText,
    val isError: Boolean
)

data class VaultListUiState(
    val items: List<VaultItemUi> = emptyList(),
    val isCheckingOriginals: Boolean = false,
    val deepVerifyProgress: Pair<Int, Int>? = null,
    val exportProgress: Pair<Int, Int>? = null,
    val notice: NoticeMessage? = null,
    val recoveryBannerCount: Int = 0
)

private data class StatusMaps(
    val quick: Map<Long, VaultStorage.QuickCheckStatus>,
    val deep: Map<Long, VaultStorage.VaultIntegrity>,
    val original: Map<Long, OriginalChecker.OriginalStatus>,
    val restoring: Set<Long>
)

private data class UiMeta(
    val checkingOriginals: Boolean,
    val deepVerifyProgress: Pair<Int, Int>?,
    val exportProgress: Pair<Int, Int>?,
    val notice: NoticeMessage?,
    val recoveryBannerCount: Int
)

class VaultViewModel(
    private val repository: PhotoRepository,
    private val savedState: SavedStateHandle,
    recoverySummaryFlow: StateFlow<VaultCoordinator.RecoverySummary?> = MutableStateFlow(null),
    private val onDismissRecovery: () -> Unit = {}
) : ViewModel() {

    private val _protection = MutableStateFlow(restoreInitialProtectState(savedState))
    val protection: StateFlow<ProtectUiState> = _protection.asStateFlow()

    private val quickChecks = MutableStateFlow<Map<Long, VaultStorage.QuickCheckStatus>>(emptyMap())
    private val deepIntegrities = MutableStateFlow<Map<Long, VaultStorage.VaultIntegrity>>(emptyMap())
    private val originalStatuses = MutableStateFlow<Map<Long, OriginalChecker.OriginalStatus>>(emptyMap())
    private val restoringPhotoIds = MutableStateFlow<Set<Long>>(emptySet())
    private val isCheckingOriginals = MutableStateFlow(false)
    private val deepVerifyProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Non-null while an export is queued or running. The total is 0 until the worker reports it. */
    private val exportProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    private val noticeState = MutableStateFlow<NoticeMessage?>(null)

    private var latestEntities: List<ProtectedPhotoEntity> = emptyList()
    private var lastOriginalCheckAtMs: Long = 0L
    private var originalCheckJob: Job? = null
    private var deepVerifyJob: Job? = null
    private var activeBatchJob: Job? = null

    private val statusMapsFlow = combine(
        quickChecks,
        deepIntegrities,
        originalStatuses,
        restoringPhotoIds
    ) { quick, deep, original, restoring ->
        StatusMaps(quick, deep, original, restoring)
    }

    private val uiMetaFlow = combine(
        isCheckingOriginals,
        deepVerifyProgress,
        exportProgress,
        noticeState,
        recoverySummaryFlow
    ) { checkingOriginals, verifyProg, exportProg, notice, recovery ->
        UiMeta(
            checkingOriginals = checkingOriginals,
            deepVerifyProgress = verifyProg,
            exportProgress = exportProg,
            notice = notice,
            recoveryBannerCount = recovery?.recoveredCount ?: 0
        )
    }

    val vaultState: StateFlow<VaultListUiState> = combine(
        repository.observeAll(),
        statusMapsFlow,
        uiMetaFlow
    ) { photos, statuses, meta ->
        val items = photos.map { entity ->
            VaultItemUi(
                entity = entity,
                quickStatus = statuses.quick[entity.id] ?: repository.quickCheck(entity),
                deepIntegrity = statuses.deep[entity.id],
                originalStatus = statuses.original[entity.id] ?: OriginalChecker.OriginalStatus.UNCHECKED,
                isRestoring = entity.id in statuses.restoring
            )
        }
        VaultListUiState(
            items = items,
            isCheckingOriginals = meta.checkingOriginals,
            deepVerifyProgress = meta.deepVerifyProgress,
            exportProgress = meta.exportProgress,
            notice = meta.notice,
            recoveryBannerCount = meta.recoveryBannerCount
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

        val pendingWorkIds = savedState.get<ArrayList<String>>(KEY_PROTECT_WORK_IDS).orEmpty()
            .mapNotNull { raw -> runCatching { UUID.fromString(raw) }.getOrNull() }
        if (pendingWorkIds.isNotEmpty()) {
            observeProtectBatch(pendingWorkIds)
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

        viewModelScope.launch {
            val savedExportId = savedState.get<String>(KEY_EXPORT_WORK_ID)
                ?.let { raw -> runCatching { UUID.fromString(raw) }.getOrNull() }
            // An export can outlive the app being swiped away, which also discards the saved state.
            (savedExportId ?: repository.runningExportId())?.let { observeExport(it) }
        }
    }

    fun onForeground() {
        val current = latestEntities
        if (current.isEmpty()) return
        refreshQuickChecks(current)
        val now = System.currentTimeMillis()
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
                // Copies deleted while verifying report MISSING; they are not a problem to warn about.
                val remainingIds = repository.observeAll().first().mapTo(mutableSetOf()) { it.id }
                deepIntegrities.value = deepIntegrities.value.filterKeys { it in remainingIds }
                val verifiedIds = current.map { it.id }.filter { it in remainingIds }
                val invalid = verifiedIds.count {
                    deepIntegrities.value[it] != VaultStorage.VaultIntegrity.VERIFIED
                }
                noticeState.value = if (invalid == 0) {
                    NoticeMessage(UiText.StringResource(R.string.deep_verify_all_ok, verifiedIds.size), isError = false)
                } else {
                    NoticeMessage(UiText.StringResource(R.string.deep_verify_issues, invalid), isError = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                noticeState.value = NoticeMessage(UiText.StringResource(R.string.deep_verify_failed), isError = true)
            } finally {
                deepVerifyProgress.value = null
            }
        }
    }

    fun onPhotoPicked(uri: Uri?) {
        if (uri == null) return
        onPhotosPicked(listOf(uri))
    }

    fun onPhotosPicked(uris: List<Uri>) {
        val distinctUris = uris.distinctBy { it.toString() }
        if (distinctUris.isEmpty() || _protection.value.isBusy) return

        savedState[KEY_SELECTED_URIS] = ArrayList<String>()
        savedState[KEY_SELECTED_NAMES] = ArrayList<String>()
        _protection.value = ProtectUiState(
            phase = ProtectPhase.READING_SELECTION,
            message = UiText.StringResource(R.string.protect_reading_selection)
        )

        viewModelScope.launch {
            try {
                val selections = readSelections(distinctUris)
                savedState[KEY_SELECTED_URIS] = ArrayList(selections.map { it.uri })
                savedState[KEY_SELECTED_NAMES] = ArrayList(selections.map { it.displayName })
                _protection.value = ProtectUiState(
                    selectedPhotos = selections,
                    totalCount = selections.size,
                    phase = ProtectPhase.READY
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failProtect(selectionErrorText(failure))
            }
        }
    }

    /**
     * One unreadable photo must not discard the whole batch: it stays selected under a placeholder
     * name and its worker reports the real error. Fails only when no photo could be read.
     */
    private suspend fun readSelections(uris: List<Uri>): List<SelectedPhoto> {
        var readable = 0
        var firstFailure: Exception? = null
        val selections = uris.map { uri ->
            val name = try {
                repository.readDisplayName(uri).also { readable++ }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (firstFailure == null) firstFailure = failure
                VaultSidecar.sanitizeDisplayName(null)
            }
            SelectedPhoto(uri = uri.toString(), displayName = name)
        }
        firstFailure?.let { if (readable == 0) throw it }
        return selections
    }

    fun onPickerUnavailable() {
        if (!_protection.value.isBusy) {
            failProtect(UiText.StringResource(R.string.error_picker_unavailable))
        }
    }

    fun protectSelectedPhotos() {
        val current = _protection.value
        if (!current.canProtect) return
        val targets = current.selectedPhotos

        _protection.value = current.copy(
            completedCount = 0,
            totalCount = targets.size,
            phase = ProtectPhase.SUBMITTING,
            message = UiText.StringResource(R.string.protect_preparing)
        )

        viewModelScope.launch {
            try {
                val workIds = targets.map { item ->
                    repository.enqueueProtect(Uri.parse(item.uri))
                }.distinct()
                savedState[KEY_PROTECT_WORK_IDS] = ArrayList(workIds.map { it.toString() })
                observeProtectBatch(workIds)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failProtect(selectionErrorText(failure))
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
                noticeState.value = NoticeMessage(UiText.StringResource(R.string.restore_start_failed), isError = true)
            }
        }
    }

    fun deletePhoto(photoId: Long) {
        if (photoId in restoringPhotoIds.value) return
        viewModelScope.launch {
            try {
                val deleted = repository.deletePhoto(photoId)
                if (deleted) {
                    quickChecks.value = quickChecks.value - photoId
                    deepIntegrities.value = deepIntegrities.value - photoId
                    originalStatuses.value = originalStatuses.value - photoId
                    noticeState.value = NoticeMessage(UiText.StringResource(R.string.delete_succeeded), isError = false)
                } else {
                    noticeState.value = NoticeMessage(UiText.StringResource(R.string.delete_failed), isError = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                noticeState.value = NoticeMessage(UiText.StringResource(R.string.delete_failed), isError = true)
            }
        }
    }

    fun exportVault(folder: Uri) {
        if (exportProgress.value != null) return
        exportProgress.value = 0 to 0
        noticeState.value = null
        viewModelScope.launch {
            val workId = try {
                repository.enqueueExport(folder)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                exportProgress.value = null
                noticeState.value = NoticeMessage(UiText.StringResource(R.string.export_start_failed), isError = true)
                return@launch
            }
            savedState[KEY_EXPORT_WORK_ID] = workId.toString()
            observeExport(workId)
        }
    }

    fun cancelExport() {
        repository.cancelExport()
    }

    fun onFolderPickerUnavailable() {
        noticeState.value = NoticeMessage(UiText.StringResource(R.string.error_folder_picker_unavailable), isError = true)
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
                // Individual failures map to INACCESSIBLE.
            } finally {
                // A cancelled job's cleanup can run after its replacement has already started.
                if (originalCheckJob === coroutineContext[Job] || originalCheckJob?.isActive != true) {
                    isCheckingOriginals.value = false
                }
            }
        }
    }

    private fun observeProtectBatch(workIds: List<UUID>) {
        activeBatchJob?.cancel()
        val total = workIds.size
        _protection.value = _protection.value.copy(
            completedCount = 0,
            totalCount = total,
            phase = ProtectPhase.RUNNING,
            message = UiText.StringResource(R.string.protect_batch_progress, 0, total)
        )

        activeBatchJob = viewModelScope.launch {
            val outcomes = ConcurrentHashMap<UUID, WorkInfo?>()
            val watchers = workIds.map { workId ->
                launch {
                    repository.observeWork(workId).first { info ->
                        val finished = info == null || info.state.isFinished
                        if (finished) {
                            outcomes[workId] = info
                            val done = outcomes.size
                            if (done < total) {
                                _protection.value = _protection.value.copy(
                                    completedCount = done,
                                    totalCount = total,
                                    phase = ProtectPhase.RUNNING,
                                    message = UiText.StringResource(R.string.protect_batch_progress, done, total)
                                )
                            }
                        }
                        finished
                    }
                }
            }
            watchers.forEach { it.join() }

            savedState[KEY_PROTECT_WORK_IDS] = ArrayList<String>()
            summarizeProtectBatch(workIds, outcomes)
        }
    }

    private fun summarizeProtectBatch(workIds: List<UUID>, outcomes: Map<UUID, WorkInfo?>) {
        if (workIds.size == 1) {
            val info = outcomes[workIds.single()]
            when (info?.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val photoId = info.outputData.getLong(ProtectPhotoWorker.KEY_PHOTO_ID, 0L)
                    val already = info.outputData.getBoolean(ProtectPhotoWorker.KEY_ALREADY_PROTECTED, false)
                    if (photoId <= 0L) {
                        failProtect(UiText.StringResource(R.string.protect_unconfirmed))
                    } else {
                        val msg = if (already) {
                            UiText.StringResource(R.string.protect_succeeded_already)
                        } else {
                            UiText.StringResource(R.string.protect_succeeded_single)
                        }
                        _protection.value = _protection.value.copy(
                            completedCount = 1,
                            totalCount = 1,
                            phase = ProtectPhase.SUCCEEDED,
                            message = msg
                        )
                    }
                }
                WorkInfo.State.FAILED -> failProtect(
                    protectWorkerErrorText(info.outputData.getString(ProtectPhotoWorker.KEY_ERROR_CODE))
                )
                WorkInfo.State.CANCELLED -> failProtect(UiText.StringResource(R.string.protect_cancelled))
                null -> failProtect(UiText.StringResource(R.string.protect_work_missing))
                else -> failProtect(UiText.StringResource(R.string.error_worker_generic))
            }
            return
        }

        var newlyProtected = 0
        var alreadyProtected = 0
        var failed = 0
        var lastErrorCode: String? = null

        for (id in workIds) {
            val info = outcomes[id]
            when (info?.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val photoId = info.outputData.getLong(ProtectPhotoWorker.KEY_PHOTO_ID, 0L)
                    if (photoId <= 0L) {
                        failed++
                    } else if (info.outputData.getBoolean(ProtectPhotoWorker.KEY_ALREADY_PROTECTED, false)) {
                        alreadyProtected++
                    } else {
                        newlyProtected++
                    }
                }
                WorkInfo.State.FAILED -> {
                    failed++
                    lastErrorCode = info.outputData.getString(ProtectPhotoWorker.KEY_ERROR_CODE)
                }
                else -> failed++
            }
        }

        when {
            failed == 0 -> {
                _protection.value = _protection.value.copy(
                    completedCount = workIds.size,
                    totalCount = workIds.size,
                    phase = ProtectPhase.SUCCEEDED,
                    message = UiText.StringResource(R.string.protect_succeeded_batch, newlyProtected, alreadyProtected)
                )
            }
            newlyProtected == 0 && alreadyProtected == 0 -> {
                failProtect(protectWorkerErrorText(lastErrorCode))
            }
            else -> {
                _protection.value = _protection.value.copy(
                    completedCount = workIds.size,
                    totalCount = workIds.size,
                    phase = ProtectPhase.FAILED,
                    message = UiText.StringResource(
                        R.string.protect_partial_failure,
                        newlyProtected,
                        alreadyProtected,
                        failed
                    )
                )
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
                        noticeState.value = when (info?.state) {
                            WorkInfo.State.SUCCEEDED -> NoticeMessage(
                                UiText.StringResource(R.string.restore_succeeded),
                                isError = false
                            )
                            WorkInfo.State.FAILED -> NoticeMessage(
                                restoreErrorText(info.outputData.getString(RestorePhotoWorker.KEY_ERROR_CODE)),
                                isError = true
                            )
                            WorkInfo.State.CANCELLED -> NoticeMessage(
                                UiText.StringResource(R.string.restore_cancelled),
                                isError = true
                            )
                            else -> NoticeMessage(
                                UiText.StringResource(R.string.restore_unknown),
                                isError = true
                            )
                        }
                    }
                    finished
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                restoringPhotoIds.value = restoringPhotoIds.value - photoId
                removeSavedRestoreWork(photoId)
                noticeState.value = NoticeMessage(
                    UiText.StringResource(R.string.restore_track_failed),
                    isError = true
                )
            }
        }
    }

    private suspend fun observeExport(workId: UUID) {
        val finished = repository.observeWork(workId).first { info ->
            if (info != null && !info.state.isFinished) {
                val completed = info.progress.getInt(ExportVaultWorker.KEY_COMPLETED, 0)
                val total = info.progress.getInt(ExportVaultWorker.KEY_TOTAL, 0)
                // Progress is cleared while a retry is queued; keep showing the last known one.
                if (total > 0 || exportProgress.value == null) exportProgress.value = completed to total
            }
            info == null || info.state.isFinished
        }
        savedState.remove<String>(KEY_EXPORT_WORK_ID)
        exportProgress.value = null
        noticeState.value = exportNotice(finished)
    }

    private fun failProtect(message: UiText) {
        savedState[KEY_PROTECT_WORK_IDS] = ArrayList<String>()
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
        private const val KEY_SELECTED_URIS = "selected_uris"
        private const val KEY_SELECTED_NAMES = "selected_names"
        private const val KEY_PROTECT_WORK_IDS = "protect_work_ids"
        private const val KEY_RESTORE_WORKS = "restore_works"
        private const val KEY_EXPORT_WORK_ID = "export_work_id"

        private fun restoreInitialProtectState(savedState: SavedStateHandle): ProtectUiState {
            val uris = savedState.get<ArrayList<String>>(KEY_SELECTED_URIS).orEmpty()
            val names = savedState.get<ArrayList<String>>(KEY_SELECTED_NAMES).orEmpty()
            if (uris.isEmpty()) return ProtectUiState()
            val selected = uris.mapIndexed { index, uri ->
                SelectedPhoto(uri = uri, displayName = names.getOrElse(index) { "Photo" })
            }
            return ProtectUiState(
                selectedPhotos = selected,
                totalCount = selected.size,
                phase = ProtectPhase.READY
            )
        }

        private fun selectionErrorText(failure: Exception): UiText = when (failure) {
            is SecurityException -> UiText.StringResource(R.string.error_selection_security)
            is IOException -> UiText.StringResource(R.string.error_selection_io)
            is IllegalArgumentException -> UiText.StringResource(R.string.error_selection_unsupported)
            else -> UiText.StringResource(R.string.error_selection_generic)
        }

        private fun protectWorkerErrorText(code: String?): UiText = when (code) {
            "ACCESS_DENIED" -> UiText.StringResource(R.string.error_worker_access_denied)
            "FILE_UNAVAILABLE", "PROVIDER_ERROR", "INVALID_INPUT" ->
                UiText.StringResource(R.string.error_worker_file_unavailable)
            "EMPTY_SOURCE" -> UiText.StringResource(R.string.error_worker_empty_source)
            "INTEGRITY_ERROR" -> UiText.StringResource(R.string.error_worker_integrity)
            "DATABASE_ERROR" -> UiText.StringResource(R.string.error_worker_database)
            "IO_ERROR" -> UiText.StringResource(R.string.error_worker_io)
            else -> UiText.StringResource(R.string.error_worker_generic)
        }

        private fun restoreErrorText(code: String?): UiText = when (code) {
            "VAULT_INVALID" -> UiText.StringResource(R.string.restore_failed_vault_invalid)
            "RESTORE_VERIFY_FAILED" -> UiText.StringResource(R.string.restore_failed_verify)
            "ACCESS_DENIED" -> UiText.StringResource(R.string.restore_failed_access_denied)
            "RECORD_NOT_FOUND" -> UiText.StringResource(R.string.restore_failed_not_found)
            else -> UiText.StringResource(R.string.restore_failed_generic)
        }

        private fun exportNotice(info: WorkInfo?): NoticeMessage {
            val output = info?.outputData
            val exported = output?.getInt(ExportVaultWorker.KEY_EXPORTED, 0) ?: 0
            return when (info?.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val folder = output?.getString(ExportVaultWorker.KEY_FOLDER_NAME).orEmpty()
                    val skipped = output?.getInt(ExportVaultWorker.KEY_SKIPPED, 0) ?: 0
                    if (skipped == 0) {
                        NoticeMessage(UiText.StringResource(R.string.export_succeeded, exported, folder), isError = false)
                    } else {
                        NoticeMessage(
                            UiText.StringResource(R.string.export_partial, exported, folder, skipped),
                            isError = true
                        )
                    }
                }
                WorkInfo.State.CANCELLED ->
                    NoticeMessage(UiText.StringResource(R.string.export_cancelled), isError = false)
                WorkInfo.State.FAILED -> NoticeMessage(
                    when (output?.getString(ExportVaultWorker.KEY_ERROR_CODE)) {
                        "NOTHING_TO_EXPORT" -> UiText.StringResource(R.string.export_failed_nothing)
                        "NO_SPACE" -> UiText.StringResource(R.string.export_failed_no_space, exported)
                        "ACCESS_DENIED" -> UiText.StringResource(R.string.export_failed_access_denied, exported)
                        else -> UiText.StringResource(R.string.export_failed_generic, exported)
                    },
                    isError = true
                )
                else -> NoticeMessage(UiText.StringResource(R.string.export_unknown), isError = true)
            }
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
