package io.github.lead21pc.photoprotector.ui

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lead21pc.photoprotector.R
import io.github.lead21pc.photoprotector.data.OriginalChecker
import io.github.lead21pc.photoprotector.data.ProtectedPhotoEntity
import io.github.lead21pc.photoprotector.storage.VaultStorage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(
    viewModel: VaultViewModel,
    thumbnailLoader: ThumbnailLoader
) {
    val protection by viewModel.protection.collectAsStateWithLifecycle()
    val vaultState by viewModel.vaultState.collectAsStateWithLifecycle()
    var detailEntity by remember { mutableStateOf<ProtectedPhotoEntity?>(null) }
    var showExportDialog by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<ProtectedPhotoEntity?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onForeground()
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.onPhotosPicked(uris)
        }
    }

    val exportFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { folder ->
        if (folder != null) {
            viewModel.exportVault(folder)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    TextButton(
                        enabled = vaultState.items.isNotEmpty() && vaultState.exportProgress == null,
                        onClick = { showExportDialog = true }
                    ) {
                        Text(stringResource(R.string.action_export))
                    }
                    val verifying = vaultState.deepVerifyProgress != null
                    TextButton(
                        enabled = vaultState.items.isNotEmpty() && !verifying,
                        onClick = viewModel::runDeepVerifyAll
                    ) {
                        Text(
                            stringResource(
                                if (verifying) R.string.action_verifying else R.string.action_verify_integrity
                            )
                        )
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "protect_card") {
                ProtectActionCard(
                    protection = protection,
                    onChoosePhotos = {
                        try {
                            pickerLauncher.launch(arrayOf("image/*"))
                        } catch (_: ActivityNotFoundException) {
                            viewModel.onPickerUnavailable()
                        } catch (_: SecurityException) {
                            viewModel.onPickerUnavailable()
                        }
                    },
                    onProtect = viewModel::protectSelectedPhotos
                )
            }

            if (vaultState.recoveryBannerCount > 0) {
                item(key = "recovery_banner") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(
                                text = stringResource(R.string.recovery_banner_message, vaultState.recoveryBannerCount),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            TextButton(onClick = viewModel::dismissRecoveryBanner) {
                                Text(stringResource(R.string.action_acknowledge))
                            }
                        }
                    }
                }
            }

            vaultState.notice?.let { notice ->
                item(key = "notice_banner") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (notice.isError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            }
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = notice.text.asString(),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            TextButton(onClick = viewModel::dismissNotice) {
                                Text(stringResource(R.string.action_close))
                            }
                        }
                    }
                }
            }

            vaultState.deepVerifyProgress?.let { (done, total) ->
                item(key = "deep_verify_progress") {
                    Column(Modifier.fillMaxWidth()) {
                        LinearProgressIndicator(
                            progress = { if (total > 0) done.toFloat() / total else 0f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.deep_verify_progress, done, total),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            vaultState.exportProgress?.let { (done, total) ->
                item(key = "export_progress") {
                    Column(Modifier.fillMaxWidth()) {
                        if (total > 0) {
                            LinearProgressIndicator(
                                progress = { done.toFloat() / total },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (total > 0) {
                                    stringResource(R.string.export_progress, done, total)
                                } else {
                                    stringResource(R.string.export_preparing)
                                },
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(onClick = viewModel::cancelExport) {
                                Text(stringResource(R.string.action_cancel))
                            }
                        }
                    }
                }
            }

            val inaccessibleCount = vaultState.items.count {
                it.originalStatus == OriginalChecker.OriginalStatus.INACCESSIBLE
            }
            if (inaccessibleCount > 0) {
                item(key = "inaccessible_warning") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = stringResource(R.string.inaccessible_warning_banner, inaccessibleCount),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            item(key = "list_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.vault_section_title, vaultState.items.size),
                        style = MaterialTheme.typography.titleMedium
                    )
                    TextButton(
                        enabled = vaultState.items.isNotEmpty() && !vaultState.isCheckingOriginals,
                        onClick = viewModel::recheckOriginals
                    ) {
                        Text(
                            stringResource(
                                if (vaultState.isCheckingOriginals) {
                                    R.string.action_rechecking
                                } else {
                                    R.string.action_recheck_originals
                                }
                            )
                        )
                    }
                }
            }

            if (vaultState.items.isEmpty()) {
                item(key = "empty_state") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                text = stringResource(R.string.vault_empty_title),
                                style = MaterialTheme.typography.titleSmall
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.vault_empty_subtitle),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            } else {
                items(vaultState.items, key = { it.entity.id }) { item ->
                    VaultPhotoCard(
                        item = item,
                        thumbnailLoader = thumbnailLoader,
                        onRestore = { viewModel.restorePhoto(item.entity.id) },
                        onShowDetails = { detailEntity = item.entity },
                        onRequestDelete = { deleteCandidate = item.entity }
                    )
                }
            }

            item(key = "storage_boundary_note") {
                Text(
                    text = stringResource(R.string.storage_boundary_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    detailEntity?.let { entity ->
        PhotoDetailsDialog(entity = entity, onDismiss = { detailEntity = null })
    }

    if (showExportDialog) {
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text(stringResource(R.string.export_dialog_title)) },
            text = {
                Text(
                    text = stringResource(R.string.export_dialog_body),
                    modifier = Modifier.verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExportDialog = false
                        try {
                            exportFolderLauncher.launch(null)
                        } catch (_: ActivityNotFoundException) {
                            viewModel.onFolderPickerUnavailable()
                        }
                    }
                ) {
                    Text(stringResource(R.string.action_choose_folder))
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    deleteCandidate?.let { entity ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_confirm_body, entity.displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deletePhoto(entity.id)
                        deleteCandidate = null
                    }
                ) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun ProtectActionCard(
    protection: ProtectUiState,
    onChoosePhotos: () -> Unit,
    onProtect: () -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    enabled = !protection.isBusy,
                    onClick = onChoosePhotos
                ) {
                    Text(stringResource(R.string.action_choose_photos))
                }
                Button(
                    enabled = protection.canProtect,
                    onClick = onProtect
                ) {
                    Text(
                        if (protection.selectedPhotos.size > 1) {
                            stringResource(R.string.action_protect_count, protection.selectedPhotos.size)
                        } else {
                            stringResource(R.string.action_protect)
                        }
                    )
                }
            }
            if (protection.selectedPhotos.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                val summary = if (protection.selectedPhotos.size == 1) {
                    stringResource(R.string.selected_single, protection.selectedPhotos.first().displayName)
                } else {
                    stringResource(
                        R.string.selected_multiple,
                        protection.selectedPhotos.size,
                        protection.selectedPhotos.first().displayName
                    )
                }
                Text(
                    text = summary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.protect_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (protection.isBusy) {
                Spacer(Modifier.height(8.dp))
                if (protection.phase == ProtectPhase.RUNNING && protection.totalCount > 1) {
                    LinearProgressIndicator(
                        progress = { protection.completedCount.toFloat() / protection.totalCount.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            protection.message?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message.asString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (protection.phase == ProtectPhase.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
            }
        }
    }
}

@Composable
private fun VaultPhotoCard(
    item: VaultItemUi,
    thumbnailLoader: ThumbnailLoader,
    onRestore: () -> Unit,
    onShowDetails: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val context = LocalContext.current
    val entity = item.entity
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, entity.vaultFileName) {
        value = thumbnailLoader.load(entity.vaultFileName)
    }

    val vaultHealthy = when {
        item.deepIntegrity != null -> item.deepIntegrity == VaultStorage.VaultIntegrity.VERIFIED
        else -> item.quickStatus == VaultStorage.QuickCheckStatus.OK ||
            item.quickStatus == VaultStorage.QuickCheckStatus.CHANGED
    }

    val (vaultLabelRes, vaultIsError) = when (item.deepIntegrity) {
        VaultStorage.VaultIntegrity.VERIFIED -> R.string.vault_status_verified to false
        VaultStorage.VaultIntegrity.CORRUPT -> R.string.vault_status_corrupt to true
        VaultStorage.VaultIntegrity.MISSING -> R.string.vault_status_missing to true
        VaultStorage.VaultIntegrity.UNAVAILABLE -> R.string.vault_status_unavailable to true
        null -> when (item.quickStatus) {
            VaultStorage.QuickCheckStatus.OK -> R.string.vault_status_ok to false
            VaultStorage.QuickCheckStatus.CHANGED -> R.string.vault_status_changed to true
            VaultStorage.QuickCheckStatus.MISSING -> R.string.vault_status_missing to true
            VaultStorage.QuickCheckStatus.UNAVAILABLE -> R.string.vault_status_unavailable to true
        }
    }

    val (originalLabelRes, originalIsWarning) = when (item.originalStatus) {
        OriginalChecker.OriginalStatus.UNCHECKED -> R.string.original_status_unchecked to false
        OriginalChecker.OriginalStatus.AVAILABLE -> R.string.original_status_available to false
        OriginalChecker.OriginalStatus.INACCESSIBLE -> R.string.original_status_inaccessible to true
    }

    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = thumbnail
                    if (bmp != null) {
                        Image(
                            bitmap = bmp,
                            contentDescription = entity.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = entity.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${Formatter.formatShortFileSize(context, entity.sizeBytes)} • ${formatDateTime(entity.createdAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(vaultLabelRes),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (vaultIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(originalLabelRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (originalIsWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    enabled = !item.isRestoring,
                    onClick = onRequestDelete
                ) {
                    Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onShowDetails) {
                    Text(stringResource(R.string.action_details))
                }
                val canRestore = vaultHealthy && !item.isRestoring
                if (item.originalStatus == OriginalChecker.OriginalStatus.INACCESSIBLE) {
                    Button(enabled = canRestore, onClick = onRestore) {
                        RestoreButtonLabel(item.isRestoring)
                    }
                } else {
                    OutlinedButton(enabled = canRestore, onClick = onRestore) {
                        RestoreButtonLabel(item.isRestoring)
                    }
                }
            }
        }
    }
}

@Composable
private fun RestoreButtonLabel(isRestoring: Boolean) {
    if (isRestoring) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.action_restoring))
    } else {
        Text(stringResource(R.string.action_restore))
    }
}

@Composable
private fun PhotoDetailsDialog(
    entity: ProtectedPhotoEntity,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val unknownDate = stringResource(R.string.date_unknown)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.details_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DetailRow(stringResource(R.string.details_file_name), entity.displayName)
                DetailRow(stringResource(R.string.details_mime_type), entity.mimeType)
                DetailRow(stringResource(R.string.details_size), Formatter.formatFileSize(context, entity.sizeBytes))
                DetailRow(stringResource(R.string.details_protected_at), formatDateTime(entity.createdAt, unknownDate))
                DetailRow(stringResource(R.string.details_last_verified), formatDateTime(entity.lastVerifiedAt, unknownDate))
                DetailRow(stringResource(R.string.details_sha256), entity.sha256)
                DetailRow(
                    stringResource(R.string.details_original_source),
                    entity.originalUri.ifBlank { stringResource(R.string.details_original_recovered) }
                )
                entity.lastRestoredAt?.let { restoredAt ->
                    DetailRow(stringResource(R.string.details_last_restored), formatDateTime(restoredAt, unknownDate))
                }
                entity.lastRestoredUri?.let { restoredUri ->
                    DetailRow(stringResource(R.string.details_restored_uri), restoredUri)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

private fun formatDateTime(epochMs: Long, fallback: String = "Unknown"): String {
    if (epochMs <= 0L) return fallback
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
}
