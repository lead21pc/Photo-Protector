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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        viewModel.onForeground()
    }

    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        viewModel.onPhotoPicked(uri)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Protected Photos") },
                actions = {
                    val verifying = vaultState.deepVerifyProgress != null
                    TextButton(
                        enabled = vaultState.items.isNotEmpty() && !verifying,
                        onClick = viewModel::runDeepVerifyAll
                    ) {
                        Text(if (verifying) "Đang xác minh…" else "Kiểm tra toàn vẹn")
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
                    onChoosePhoto = {
                        try {
                            pickerLauncher.launch(arrayOf("image/*"))
                        } catch (_: ActivityNotFoundException) {
                            viewModel.onPickerUnavailable()
                        } catch (_: SecurityException) {
                            viewModel.onPickerUnavailable()
                        }
                    },
                    onProtect = viewModel::protectSelectedPhoto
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
                                text = "Đã tự động phục hồi ${vaultState.recoveryBannerCount} bản sao từ thư mục kho sau sự cố cơ sở dữ liệu.",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            TextButton(onClick = viewModel::dismissRecoveryBanner) {
                                Text("Đã hiểu")
                            }
                        }
                    }
                }
            }

            vaultState.noticeMessage?.let { msg ->
                item(key = "notice_banner") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (vaultState.noticeIsError) {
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
                                text = msg,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            TextButton(onClick = viewModel::dismissNotice) {
                                Text("Đóng")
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
                            text = "Đang kiểm tra SHA-256: $done / $total ảnh…",
                            style = MaterialTheme.typography.bodySmall
                        )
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
                                text = "Có $inaccessibleCount ảnh gốc không truy cập được (có thể đã bị xoá hoặc thu hồi quyền). Bạn có thể bấm Khôi phục từ bản sao trong kho.",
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
                        text = "Ảnh trong kho (${vaultState.items.size})",
                        style = MaterialTheme.typography.titleMedium
                    )
                    TextButton(
                        enabled = vaultState.items.isNotEmpty() && !vaultState.isCheckingOriginals,
                        onClick = viewModel::recheckOriginals
                    ) {
                        Text(if (vaultState.isCheckingOriginals) "Đang kiểm tra…" else "Kiểm tra ảnh gốc")
                    }
                }
            }

            if (vaultState.items.isEmpty()) {
                item(key = "empty_state") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                text = "Chưa có ảnh nào trong kho",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Chọn một ảnh rồi bấm Bảo vệ để tạo bản sao riêng an toàn trong máy.",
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
                        onShowDetails = { detailEntity = item.entity }
                    )
                }
            }

            item(key = "storage_boundary_note") {
                Text(
                    text = "Lưu ý: Bản sao được lưu riêng trong ứng dụng (100% offline). Gỡ ứng dụng hoặc xoá dữ liệu ứng dụng sẽ làm mất các bản sao này.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    detailEntity?.let { entity ->
        PhotoDetailsDialog(entity = entity, onDismiss = { detailEntity = null })
    }
}

@Composable
private fun ProtectActionCard(
    protection: ProtectUiState,
    onChoosePhoto: () -> Unit,
    onProtect: () -> Unit
) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    enabled = !protection.isBusy,
                    onClick = onChoosePhoto
                ) {
                    Text("Chọn ảnh")
                }
                Button(
                    enabled = protection.canProtect,
                    onClick = onProtect
                ) {
                    Text("Bảo vệ")
                }
            }
            protection.displayName?.let { name ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Đã chọn: $name",
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Tạo bản sao riêng trong máy, không sửa hay xoá ảnh gốc.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (protection.isBusy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            protection.message?.let { message ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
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
    onShowDetails: () -> Unit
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

    val (vaultLabel, vaultIsError) = when (item.deepIntegrity) {
        VaultStorage.VaultIntegrity.VERIFIED -> "Đã xác minh SHA-256" to false
        VaultStorage.VaultIntegrity.CORRUPT -> "Bản sao bị hỏng" to true
        VaultStorage.VaultIntegrity.MISSING -> "Thiếu bản sao trong kho" to true
        VaultStorage.VaultIntegrity.UNAVAILABLE -> "Không đọc được bản sao" to true
        null -> when (item.quickStatus) {
            VaultStorage.QuickCheckStatus.OK -> "Bản sao an toàn" to false
            VaultStorage.QuickCheckStatus.CHANGED -> "Tệp thay đổi — cần kiểm tra SHA-256" to true
            VaultStorage.QuickCheckStatus.MISSING -> "Thiếu bản sao trong kho" to true
            VaultStorage.QuickCheckStatus.UNAVAILABLE -> "Không đọc được bản sao" to true
        }
    }

    val (originalLabel, originalIsWarning) = when (item.originalStatus) {
        OriginalChecker.OriginalStatus.UNCHECKED -> "Đang kiểm tra ảnh gốc…" to false
        OriginalChecker.OriginalStatus.AVAILABLE -> "Ảnh gốc sẵn sàng" to false
        OriginalChecker.OriginalStatus.INACCESSIBLE -> "Không truy cập được ảnh gốc" to true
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
                        text = vaultLabel,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (vaultIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = originalLabel,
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
                TextButton(onClick = onShowDetails) {
                    Text("Chi tiết")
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
        Text("Đang khôi phục…")
    } else {
        Text("Khôi phục")
    }
}

@Composable
private fun PhotoDetailsDialog(
    entity: ProtectedPhotoEntity,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chi tiết bản sao") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                DetailRow("Tên tệp", entity.displayName)
                DetailRow("Định dạng", entity.mimeType)
                DetailRow("Dung lượng", Formatter.formatFileSize(context, entity.sizeBytes))
                DetailRow("Ngày bảo vệ", formatDateTime(entity.createdAt))
                DetailRow("Xác minh gần nhất", formatDateTime(entity.lastVerifiedAt))
                DetailRow("SHA-256", entity.sha256)
                DetailRow("Nguồn gốc", entity.originalUri.ifBlank { "Không có (phục hồi từ kho)" })
                entity.lastRestoredAt?.let { restoredAt ->
                    DetailRow("Khôi phục gần nhất", formatDateTime(restoredAt))
                }
                entity.lastRestoredUri?.let { restoredUri ->
                    DetailRow("URI đã khôi phục", restoredUri)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Đóng")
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

private fun formatDateTime(epochMs: Long): String {
    if (epochMs <= 0L) return "Chưa rõ"
    return SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(epochMs))
}
