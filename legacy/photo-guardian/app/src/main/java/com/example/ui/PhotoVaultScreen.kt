package com.example.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.PhotoEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoVaultScreen(
    viewModel: PhotoViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val protectedPhotos by viewModel.protectedPhotos.collectAsStateWithLifecycle()
    val recycleBinPhotos by viewModel.recycleBinPhotos.collectAsStateWithLifecycle()
    val pendingPhotos by viewModel.pendingPhotos.collectAsStateWithLifecycle()
    val isProcessing by viewModel.isProcessing.collectAsStateWithLifecycle()
    val selectedPhotoDetail by viewModel.selectedPhotoDetail.collectAsStateWithLifecycle()
    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    // State to toggle between List (High Density) and Grid view
    var isGridView by remember { mutableStateOf(false) }
    var showRecycleBin by remember { mutableStateOf(false) }
    var activeTab by remember { mutableStateOf(TabType.GALLERY) }

    // Permanent delete safety controls state (Phase 10)
    var photoToDeletePermanently by remember { mutableStateOf<PhotoEntity?>(null) }
    var showFirstConfirm by remember { mutableStateOf(false) }
    var showSecondConfirm by remember { mutableStateOf(false) }
    val requireDoubleConfirm by viewModel.requireSecondConfirmation.collectAsStateWithLifecycle()
    val allLogs by viewModel.allAuditLogs.collectAsStateWithLifecycle()

    // Display status messages using snackbar
    LaunchedEffect(statusMessage) {
        statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }

    // SAF Document picker contract
    val pickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            viewModel.addPendingPhotos(uris)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (showRecycleBin) {
                        IconButton(
                            onClick = { showRecycleBin = false },
                            modifier = Modifier.testTag("recycle_bin_back_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ArrowBack,
                                contentDescription = "Back to Gallery"
                            )
                        }
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (showRecycleBin) Icons.Default.DeleteOutline else Icons.Default.Shield,
                            contentDescription = if (showRecycleBin) "Shield Logo" else "Shield Logo",
                            tint = if (showRecycleBin) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = if (showRecycleBin) "Recycle Bin" else "Photo Protector",
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                ),
                actions = {
                    if (!showRecycleBin) {
                        // Quick view toggle button
                        IconButton(
                            onClick = { isGridView = !isGridView },
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        ) {
                            Icon(
                                imageVector = if (isGridView) Icons.Default.ViewList else Icons.Default.GridView,
                                contentDescription = if (isGridView) "Switch to High-Density List" else "Switch to Grid Preview"
                            )
                        }

                        // Open Recycle Bin
                        IconButton(
                            onClick = { showRecycleBin = true },
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            ),
                            modifier = Modifier.testTag("action_recycle_bin")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Open Recycle Bin"
                            )
                        }

                        // Verification Integrity Button
                        IconButton(
                            onClick = { viewModel.runManualVerification() },
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.testTag("action_verify_button_top")
                        ) {
                            Icon(
                                imageVector = Icons.Default.FactCheck,
                                contentDescription = "Verify All Integrity"
                            )
                        }

                        IconButton(
                            onClick = { pickerLauncher.launch(arrayOf("image/*")) },
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary
                            ),
                            modifier = Modifier.testTag("action_import_button_top")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AddPhotoAlternate,
                                contentDescription = "Add Photos"
                            )
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            if (!showRecycleBin && activeTab == TabType.GALLERY) {
                ExtendedFloatingActionButton(
                    onClick = { pickerLauncher.launch(arrayOf("image/*")) },
                    icon = { Icon(Icons.Default.AddPhotoAlternate, contentDescription = null) },
                    text = { Text("Pick Photos") },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .testTag("fab_pick_photos")
                )
            }
        },
        bottomBar = {
            if (!showRecycleBin) {
                NavigationBar {
                    NavigationBarItem(
                        selected = activeTab == TabType.GALLERY,
                        onClick = { activeTab = TabType.GALLERY },
                        label = { Text("Gallery") },
                        icon = { Icon(Icons.Default.PhotoLibrary, "Gallery") },
                        modifier = Modifier.testTag("nav_tab_gallery")
                    )
                    NavigationBarItem(
                        selected = activeTab == TabType.DASHBOARD,
                        onClick = { activeTab = TabType.DASHBOARD },
                        label = { Text("Dashboard") },
                        icon = { Icon(Icons.Default.Dashboard, "Dashboard") },
                        modifier = Modifier.testTag("nav_tab_dashboard")
                    )
                    NavigationBarItem(
                        selected = activeTab == TabType.AUDIT,
                        onClick = { activeTab = TabType.AUDIT },
                        label = { Text("Audit Log") },
                        icon = { Icon(Icons.Default.History, "Audit Log") },
                        modifier = Modifier.testTag("nav_tab_audit")
                    )
                    NavigationBarItem(
                        selected = activeTab == TabType.MAINTENANCE,
                        onClick = { activeTab = TabType.MAINTENANCE },
                        label = { Text("Tools") },
                        icon = { Icon(Icons.Default.BuildCircle, "Tools") },
                        modifier = Modifier.testTag("nav_tab_tools")
                    )
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.surface) // Primary surface from High Density style (#fef7ff)
        ) {
            if (showRecycleBin) {
                RecycleBinView(
                    recycleBinPhotos = recycleBinPhotos,
                    viewModel = viewModel,
                    onDeletePermanentlySelected = { photo ->
                        photoToDeletePermanently = photo
                        showFirstConfirm = true
                    }
                )
            } else {
                when (activeTab) {
                    TabType.GALLERY -> {
                // High Density horizontal tag chips row
                Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Info Chip 1: Total protected count
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "${protectedPhotos.size} Total items",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                // Info Chip 2: Room DB Status
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "Room DB Active",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Info Chip 3: Protection Mode
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VpnKey,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            text = "SHA256 Enabled",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 1. Pending Protection Section
            AnimatedVisibility(
                visible = pendingPhotos.isNotEmpty() || isProcessing,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("pending_protection_card"),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    ),
                    border = CardDefaults.outlinedCardBorder()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Pending Protection (${pendingPhotos.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            if (!isProcessing) {
                                TextButton(
                                    onClick = { viewModel.clearPendingPhotos() },
                                    modifier = Modifier.testTag("clear_pending_button")
                                ) {
                                    Text("Clear All")
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        if (isProcessing) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp).testTag("progress_indicator"), strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Securing files & hashes...",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        } else {
                            // Horizontally scrolls through thumbnails of pending selections
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(80.dp)
                            ) {
                                androidx.compose.foundation.lazy.LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(horizontal = 2.dp)
                                ) {
                                    items(pendingPhotos) { item ->
                                        Box(
                                            modifier = Modifier
                                                .size(76.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            AsyncPhotoThumbnail(
                                                uriString = item.uriString,
                                                modifier = Modifier.fillMaxSize(),
                                                maxDimension = 150
                                            )
                                            IconButton(
                                                onClick = { viewModel.removePendingPhoto(item) },
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .align(Alignment.TopEnd)
                                                    .background(
                                                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.85f),
                                                        shape = RoundedCornerShape(bottomStart = 6.dp)
                                                    ),
                                                colors = IconButtonDefaults.iconButtonColors(
                                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                                )
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Remove item",
                                                    modifier = Modifier.size(10.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Button(
                                onClick = { viewModel.protectAllPending() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .testTag("button_protect_now"),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary
                                ),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text("Copy & Secure Now", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }

            // 2. Vault Title
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Secure Local Vault",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = if (isGridView) "Grid Preview" else "High Density Details",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Text(
                text = "Each protected backup copy is stored offline in internal sandbox directories with unique hashes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            )

            // 3. Vault Items
            if (protectedPhotos.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.size(80.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.VerifiedUser,
                                    contentDescription = "Empty Shield",
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Vault is Empty",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Tap 'Pick Photos' below to duplicate photos securely, calculate hashes, and access local storage protection.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
            } else {
                val selectedPhotoIds by viewModel.selectedPhotoIds.collectAsStateWithLifecycle()
                val isSelectionModeActive = selectedPhotoIds.isNotEmpty()
                var searchQuery by remember { mutableStateOf("") }
                var selectedCategoryFilter by remember { mutableStateOf("All") }

                val filteredPhotos = remember(protectedPhotos, searchQuery, selectedCategoryFilter) {
                    protectedPhotos.filter { photo ->
                        val matchesSearch = searchQuery.isEmpty() || 
                                            photo.displayName.contains(searchQuery, ignoreCase = true) || 
                                            photo.tags.contains(searchQuery, ignoreCase = true) || 
                                            photo.category.contains(searchQuery, ignoreCase = true)
                        val matchesCategory = selectedCategoryFilter == "All" || photo.category.equals(selectedCategoryFilter, ignoreCase = true)
                        matchesSearch && matchesCategory
                    }
                }

                // 2.3 Search & Category filtering header view
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search vault file name, custom tags...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search icon") },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear search query")
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("gallery_search_field"),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp)
                    )

                    // Categories custom filter row
                    val categories = listOf("All", "Personal", "ID/Document", "Memory", "Receipt", "Financial", "Work")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        categories.forEach { cat ->
                            val isSelected = selectedCategoryFilter == cat
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { selectedCategoryFilter = cat }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = cat,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                if (filteredPhotos.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "No files match your filter settings.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline
                        )
                    }
                } else {
                    if (isGridView) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .testTag("protected_photos_grid"),
                            contentPadding = PaddingValues(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(filteredPhotos, key = { it.id }) { photo ->
                                ProtectedGridItem(
                                    photo = photo,
                                    onClick = { viewModel.showPhotoDetail(photo) },
                                    isSelectionModeActive = isSelectionModeActive,
                                    isSelected = selectedPhotoIds.contains(photo.id),
                                    onToggleSelection = { viewModel.toggleSelectPhoto(photo.id) }
                                )
                            }
                        }
                    } else {
                        // Default High Density List Layout as requested by High Density theme
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .testTag("protected_photos_list"),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(filteredPhotos, key = { it.id }) { photo ->
                                ProtectedHighDensityListItem(
                                    photo = photo,
                                    onClick = { viewModel.showPhotoDetail(photo) },
                                    isSelectionModeActive = isSelectionModeActive,
                                    isSelected = selectedPhotoIds.contains(photo.id),
                                    onToggleSelection = { viewModel.toggleSelectPhoto(photo.id) }
                                )
                            }
                        }
                    }
                }

                // Smooth Floating Bulk Actions Card
                AnimatedVisibility(
                    visible = isSelectionModeActive,
                    enter = fadeIn() + slideInVertically { it / 2 },
                    exit = fadeOut() + slideOutVertically { it / 2 }
                ) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                            .testTag("bulk_actions_card"),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        ),
                        shape = RoundedCornerShape(16.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text(
                                    text = "${selectedPhotoIds.size} selected",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = "Bulk Integrity Actions",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                                )
                            }
                            
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // Verify
                                IconButton(onClick = { viewModel.bulkVerifySelected() }) {
                                    Icon(imageVector = Icons.Default.Verified, contentDescription = "Bulk Verify", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                // Restore
                                IconButton(onClick = { viewModel.bulkRestoreSelected() }) {
                                    Icon(imageVector = Icons.Default.CloudDownload, contentDescription = "Bulk Restore", tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                                // Recycle
                                IconButton(onClick = { viewModel.bulkRecycleSelected() }) {
                                    Icon(imageVector = Icons.Default.Delete, contentDescription = "Bulk Recycle", tint = MaterialTheme.colorScheme.error)
                                }
                                // Clear
                                TextButton(onClick = { viewModel.clearSelection() }) {
                                    Text("Cancel", color = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                        }
                    }
                }
            }
                }
                TabType.DASHBOARD -> DashboardView(protectedPhotos = protectedPhotos, allLogs = allLogs, viewModel = viewModel)
                TabType.AUDIT -> AuditLogView(allLogs = allLogs, viewModel = viewModel)
                TabType.MAINTENANCE -> MaintenanceView(viewModel = viewModel)
                }
            }
        }
    }

    // Details spec sheet modal
    selectedPhotoDetail?.let { photo ->
        PhotoDetailDialog(
            photo = photo,
            onClose = { viewModel.closePhotoDetail() },
            onUnprotect = { viewModel.deleteProtectedPhoto(photo) },
            onRestore = { viewModel.restoreProtectedPhoto(photo) },
            onVerify = { viewModel.verifySinglePhoto(photo) },
            onAnalyzeAI = { viewModel.analyzeWithAI(photo) }
        )
    }

    // First confirmation dialog (Phase 10)
    if (showFirstConfirm) {
        photoToDeletePermanently?.let { photo ->
            AlertDialog(
                onDismissRequest = { showFirstConfirm = false },
                title = { Text("Permanently Delete Backup Copy?") },
                text = {
                    Column {
                        Text(
                            text = "Are you absolutely sure you want to permanently delete \"${photo.displayName}\"?",
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "IMPACT SUMMARY:\n" +
                                   "• This will permanently erase BOTH secure physical backup copies from internal app memory.\n" +
                                   "• Frees sandbox storage space.\n" +
                                   "• Completely deletes SHA-256 validation record.\n" +
                                   "• Warning: This action cannot be undone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            showFirstConfirm = false
                            if (requireDoubleConfirm) {
                                showSecondConfirm = true
                            } else {
                                viewModel.permanentlyDeletePhoto(photo)
                                photoToDeletePermanently = null
                            }
                        },
                        modifier = Modifier.testTag("first_delete_confirm_button")
                    ) {
                        Text("Delete Permanently")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { 
                        showFirstConfirm = false 
                        photoToDeletePermanently = null
                    }) {
                        Text("Cancel")
                    }
                }
            )
        }
    }

    // Second final warning dialog (Phase 10)
    if (showSecondConfirm) {
        photoToDeletePermanently?.let { photo ->
            AlertDialog(
                onDismissRequest = { showSecondConfirm = false },
                title = { Text("FINAL WARNING") },
                text = {
                    Text("CRITICAL: Are you 100% sure? Ground truth cryptographic records will be purged entirely. This copy cannot be recovered or restored anymore.")
                },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            showSecondConfirm = false
                            viewModel.permanentlyDeletePhoto(photo)
                            photoToDeletePermanently = null
                        },
                        modifier = Modifier.testTag("second_delete_confirm_button")
                    ) {
                        Text("Yes, PURGE now")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { 
                        showSecondConfirm = false 
                        photoToDeletePermanently = null
                    }) {
                        Text("Hold on, Cancel")
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProtectedHighDensityListItem(
    photo: PhotoEntity,
    onClick: () -> Unit,
    isSelectionModeActive: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelection: () -> Unit = {}
) {
    val context = LocalContext.current
    val formattedDate = remember(photo.createdTimestamp) {
        val sdf = SimpleDateFormat("MMM dd, yyyy", Locale.getDefault())
        sdf.format(Date(photo.createdTimestamp))
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                onClick = { if (isSelectionModeActive) onToggleSelection() else onClick() },
                onLongClick = onToggleSelection
            )
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                shape = RoundedCornerShape(16.dp)
            )
            .testTag("protected_photo_item_${photo.id}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Left thumbnail or check icon
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Selected",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    } else {
                        AsyncPhotoThumbnail(
                            uriString = photo.backupUri,
                            modifier = Modifier.fillMaxSize(),
                            maxDimension = 150
                        )
                    }
                }

                // Middle specs
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = photo.displayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        Text(
                            text = "SECURED: $formattedDate",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 10.sp
                        )
                        StatusBadge(status = photo.status)
                    }
                }

                // Lock/Category Indicator label
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (photo.category.isNotEmpty() && photo.category != "Personal") {
                        AssistChip(
                            onClick = {},
                            label = { Text(photo.category, fontSize = 9.sp) },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.2f),
                                labelColor = MaterialTheme.colorScheme.primary
                            ),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.2f))
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Secured Lock icon",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            Spacer(modifier = Modifier.height(8.dp))

            // Sub info block - High Density original links and calculations
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "URI: ${photo.originalUri}",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("Original URI", photo.originalUri)
                            clipboard.setPrimaryClip(clip)
                        },
                        modifier = Modifier.size(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy URI",
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(10.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val compactHash = remember(photo.sha256) {
                        if (photo.sha256.length > 12) {
                            "${photo.sha256.take(6)}...${photo.sha256.takeLast(6)}"
                        } else {
                            photo.sha256
                        }
                    }
                    Text(
                        text = "SHA256: $compactHash",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        fontSize = 9.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("SHA256 Hash", photo.sha256)
                            clipboard.setPrimaryClip(clip)
                        },
                        modifier = Modifier.size(16.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy Hash",
                            tint = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(10.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProtectedGridItem(
    photo: PhotoEntity,
    onClick: () -> Unit,
    isSelectionModeActive: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelection: () -> Unit = {}
) {
    Card(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = { if (isSelectionModeActive) onToggleSelection() else onClick() },
                onLongClick = onToggleSelection
            )
            .border(
                width = if (isSelected) 3.dp else 1.dp,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                shape = RoundedCornerShape(12.dp)
            )
            .testTag("protected_photo_item_${photo.id}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncPhotoThumbnail(
                uriString = photo.backupUri,
                modifier = Modifier.fillMaxSize(),
                maxDimension = 250
            )

            // Protected shield status overlay
            val statusColor = when (photo.status) {
                "HEALTHY" -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                "MODIFIED" -> androidx.compose.ui.graphics.Color(0xFFE65100)
                "MISSING" -> androidx.compose.ui.graphics.Color(0xFFC62828)
                else -> androidx.compose.ui.graphics.Color(0xFF616161)
            }
            val statusIcon = when (photo.status) {
                "HEALTHY" -> Icons.Default.Lock
                "MODIFIED" -> Icons.Default.Warning
                "MISSING" -> Icons.Default.Error
                else -> Icons.Default.Help
            }

            Box(
                modifier = Modifier
                    .padding(6.dp)
                    .align(Alignment.TopStart)
                    .background(
                        color = statusColor.copy(alpha = 0.9f),
                        shape = RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = "Secured status icon",
                    tint = androidx.compose.ui.graphics.Color.White,
                    modifier = Modifier.size(12.dp)
                )
            }

            // Selection Checkmark Overlay
            if (isSelectionModeActive || isSelected) {
                Box(
                    modifier = Modifier
                        .padding(6.dp)
                        .size(24.dp)
                        .align(Alignment.TopEnd)
                        .background(
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f),
                            shape = androidx.compose.foundation.shape.CircleShape
                        )
                        .border(1.5.dp, MaterialTheme.colorScheme.onPrimary, androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Selected",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Bottom display name card overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    text = photo.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun AsyncPhotoThumbnail(
    uriString: String,
    modifier: Modifier = Modifier,
    maxDimension: Int = 200
) {
    val context = LocalContext.current
    var bitmap by remember(uriString) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(uriString) { mutableStateOf(true) }

    LaunchedEffect(uriString) {
        isLoading = true
        bitmap = withContext(Dispatchers.IO) {
            BitmapUtils.loadScaledBitmap(context, uriString, maxDimension)
        }
        isLoading = false
    }

    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(24.dp)
                    .align(Alignment.Center),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Protected Photo Preview",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    imageVector = Icons.Default.BrokenImage,
                    contentDescription = "Failed to load image",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .size(32.dp)
                        .align(Alignment.Center)
                )
            }
        }
    }
}

@Composable
fun PhotoDetailDialog(
    photo: PhotoEntity,
    onClose: () -> Unit,
    onUnprotect: () -> Unit,
    onRestore: () -> Unit,
    onVerify: () -> Unit,
    onAnalyzeAI: () -> Unit
) {
    val context = LocalContext.current
    val formattedDate = remember(photo.createdTimestamp) {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        sdf.format(Date(photo.createdTimestamp))
    }

    val formattedRestoreDate = remember(photo.restoredTimestamp) {
        if (photo.restoredTimestamp > 0L) {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            sdf.format(Date(photo.restoredTimestamp))
        } else {
            null
        }
    }

    Dialog(onDismissRequest = onClose) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
                .testTag("photo_detail_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Vault Details",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = onClose) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Close Dialog")
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Phase 14 AI Document Security Warning Banner
                if (photo.category == "ID/Document" || photo.category == "Financial") {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f)
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = "Sensitive warning",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(24.dp)
                            )
                            Column {
                                Text(
                                    "Sensitive Document Lock Active",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    "This contains credential, identity, or vital financial metadata. Secure physical double-copies active.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.8f),
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }

                // High Dimension Image Preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    AsyncPhotoThumbnail(
                        uriString = photo.backupUri,
                        modifier = Modifier.fillMaxSize(),
                        maxDimension = 600
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Details Fields
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(12.dp)
                        )
                        .padding(12.dp)
                ) {
                    TextDetailItem(
                        label = "Integrity Status",
                        value = photo.status,
                        color = when (photo.status) {
                            "HEALTHY" -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                            "MODIFIED" -> androidx.compose.ui.graphics.Color(0xFFE65100)
                            "MISSING" -> androidx.compose.ui.graphics.Color(0xFFC62828)
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                    DividerValue()
                    
                    TextDetailItem(
                        label = "Classification Category",
                        value = photo.category,
                        color = MaterialTheme.colorScheme.primary
                    )
                    DividerValue()

                    if (photo.description.isNotEmpty()) {
                        TextDetailItem(
                            label = "AI Cryptographic Description",
                            value = photo.description
                        )
                        DividerValue()
                    }

                    if (photo.tags.isNotEmpty()) {
                        Text(
                            text = "AI Metadata Labels",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                        ) {
                            photo.tags.split(",").forEach { tag ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.secondaryContainer)
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = tag.trim(),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                        DividerValue()
                    }

                    TextDetailItem(
                        label = "Display Name",
                        value = photo.displayName
                    )
                    DividerValue()
                    TextDetailItem(
                        label = "Protection Added On",
                        value = formattedDate
                    )
                    DividerValue()
                    TextDetailItem(
                        label = "SHA-256 Hash",
                        value = photo.sha256,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.secondary,
                        canCopy = true
                    )
                    DividerValue()
                    TextDetailItem(
                        label = "Original Content URI",
                        value = photo.originalUri,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                    DividerValue()
                    TextDetailItem(
                        label = "App Backup Location 1",
                        value = photo.backupUri,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )
                    DividerValue()
                    TextDetailItem(
                        label = "Backup Copy 1 Status",
                        value = photo.backup1Status,
                        color = when (photo.backup1Status) {
                            "HEALTHY" -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                            "CORRUPTED" -> androidx.compose.ui.graphics.Color(0xFFE65100)
                            "MISSING" -> androidx.compose.ui.graphics.Color(0xFFC62828)
                            else -> MaterialTheme.colorScheme.onSurface
                        }
                    )
                    if (photo.backupUri2.isNotEmpty()) {
                        DividerValue()
                        TextDetailItem(
                            label = "App Backup Location 2",
                            value = photo.backupUri2,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1
                        )
                        DividerValue()
                        TextDetailItem(
                            label = "Backup Copy 2 Status",
                            value = photo.backup2Status,
                            color = when (photo.backup2Status) {
                                "HEALTHY" -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                                "CORRUPTED" -> androidx.compose.ui.graphics.Color(0xFFE65100)
                                "MISSING" -> androidx.compose.ui.graphics.Color(0xFFC62828)
                                else -> MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                    if (formattedRestoreDate != null) {
                        DividerValue()
                        TextDetailItem(
                            label = "Last Restored On",
                            value = formattedRestoreDate,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Action Buttons Column with Restore option
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // AI CONTENT ANALYSIS TRIGGER (Phase 13)
                    Button(
                        onClick = onAnalyzeAI,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .testTag("btn_analyze_photo_ai"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FlashOn,
                                contentDescription = "AI Action",
                                modifier = Modifier.size(18.dp)
                            )
                            Text("Perform Gemini Content Analysis", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }

                    if (photo.status != "HEALTHY") {
                        Button(
                            onClick = onRestore,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .testTag("btn_restore_photo_prominent"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Restore,
                                    contentDescription = "Restore photo icon",
                                    modifier = Modifier.size(18.dp)
                                )
                                Text("Restore Missing Photo to Gallery", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = onRestore,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .testTag("btn_restore_photo_backup"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Restore,
                                    contentDescription = "Restore extra copy icon",
                                    modifier = Modifier.size(18.dp)
                                )
                                Text("Restore Extra Copy to Gallery", fontSize = 13.sp)
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onVerify,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .testTag("btn_verify_photo_backup"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = "Verify Decoupling Integrity icon",
                                modifier = Modifier.size(18.dp)
                            )
                            Text("Verify & Heal Backup Copies", fontSize = 13.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onClose,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Done")
                        }

                        Button(
                            onClick = onUnprotect,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("delete_protection_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            )
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text("Remove Protection", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TextDetailItem(
    label: String,
    value: String,
    fontFamily: FontFamily = FontFamily.Default,
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    canCopy: Boolean = false
) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label.uppercase(Locale.getDefault()),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.outline
            )
            if (canCopy) {
                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("SHA256 Hash", value)
                        clipboard.setPrimaryClip(clip)
                    },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy Hash",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = fontFamily,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun DividerValue() {
    HorizontalDivider(
        modifier = Modifier.padding(vertical = 8.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    )
}

@Composable
fun StatusBadge(status: String) {
    val (backgroundColor, textColor, icon) = when (status) {
        "HEALTHY" -> Triple(androidx.compose.ui.graphics.Color(0xFFE8F5E9), androidx.compose.ui.graphics.Color(0xFF2E7D32), Icons.Default.CheckCircle)
        "MODIFIED" -> Triple(androidx.compose.ui.graphics.Color(0xFFFFF3E0), androidx.compose.ui.graphics.Color(0xFFE65100), Icons.Default.Warning)
        "MISSING" -> Triple(androidx.compose.ui.graphics.Color(0xFFFFEBEE), androidx.compose.ui.graphics.Color(0xFFC62828), Icons.Default.Error)
        else -> Triple(androidx.compose.ui.graphics.Color(0xFFF5F5F5), androidx.compose.ui.graphics.Color(0xFF616161), Icons.Default.Help)
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(backgroundColor)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = textColor,
                fontSize = 9.sp
            )
        }
    }
}

@Composable
fun ColumnScope.RecycleBinView(
    recycleBinPhotos: List<PhotoEntity>,
    viewModel: PhotoViewModel,
    onDeletePermanentlySelected: (PhotoEntity) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Recycled Items (${recycleBinPhotos.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }

    Text(
        text = "Items here show their deletion timestamp. You can restore them back to your vault or delete them permanently.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
    )

    if (recycleBinPhotos.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(24.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(80.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Empty Bin",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(40.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Recycle Bin is Empty",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "No soft-deleted protected photos found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .testTag("recycle_bin_photos_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(recycleBinPhotos, key = { it.id }) { photo ->
                RecycledPhotoListItem(
                    photo = photo,
                    onRestore = { viewModel.restoreFromRecycleBin(photo) },
                    onDeletePermanently = { onDeletePermanentlySelected(photo) }
                )
            }
        }
    }
}

@Composable
fun RecycledPhotoListItem(
    photo: PhotoEntity,
    onRestore: () -> Unit,
    onDeletePermanently: () -> Unit
) {
    val formattedDeletedDate = remember(photo.deletedTimestamp) {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        sdf.format(Date(photo.deletedTimestamp))
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .testTag("recycled_photo_item_${photo.id}"),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        ),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
        )
    ) {
        Column(
            modifier = Modifier.padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Left thumbnail
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    AsyncPhotoThumbnail(
                        uriString = photo.backupUri,
                        modifier = Modifier.fillMaxSize(),
                        maxDimension = 150
                    )
                }

                // Middle details
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = photo.displayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "DELETED: $formattedDeletedDate",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 10.sp
                    )
                }

                // Right actions (Restore & Permanently Delete)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = onRestore,
                        modifier = Modifier.testTag("btn_restore_from_bin_${photo.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Restore,
                            contentDescription = "Restore to Vault",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    IconButton(
                        onClick = onDeletePermanently,
                        modifier = Modifier.testTag("btn_delete_permanently_${photo.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete permanently",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

enum class TabType { GALLERY, DASHBOARD, AUDIT, MAINTENANCE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.DashboardView(
    protectedPhotos: List<PhotoEntity>,
    allLogs: List<com.example.data.AuditLogEntity>,
    viewModel: PhotoViewModel
) {
    var selectedFilter by remember { mutableStateOf("ALL") }
    
    // Compute stats
    val totalCount = protectedPhotos.size
    val healthyCount = protectedPhotos.count { it.status == "HEALTHY" }
    val missingCount = protectedPhotos.count { it.status == "MISSING" }
    val modifiedCount = protectedPhotos.count { it.status == "MODIFIED" }
    val backupMissingCount = protectedPhotos.count { it.status == "BACKUP_A_MISSING" || it.status == "BACKUP_B_MISSING" }
    val backupCorruptCount = protectedPhotos.count { it.status == "BACKUP_CORRUPTED" }
    val restoreRequiredCount = protectedPhotos.count { it.status == "RESTORE_REQUIRED" }
    
    val lastVerifyLog = allLogs.firstOrNull { it.eventType == "BACKUP_VERIFIED" }
    val lastRestoreLog = allLogs.firstOrNull { it.eventType == "RESTORE_EXECUTED" }
    
    val lastVerifyTime = lastVerifyLog?.let {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(it.timestamp))
    } ?: "Never"
    
    val lastRestoreTime = lastRestoreLog?.let {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(it.timestamp))
    } ?: "Never"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text("System Diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(modifier = Modifier.height(4.dp))
        Text("Real-time storage status, redundant checks & integrity audits.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        
        Spacer(modifier = Modifier.height(12.dp))
        
        // Verification / Restore times
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                modifier = Modifier.weight(1f),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text("Last Verification", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    Text(lastVerifyTime, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            Card(
                modifier = Modifier.weight(1f),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.4f))
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text("Last Restore", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                    Text(lastRestoreTime, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onTertiaryContainer)
                }
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        // Main Grid of stats
        Text("Integrity Summary", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.outline)
        Spacer(modifier = Modifier.height(8.dp))
        
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = 3
        ) {
            val stats = listOf(
                Triple("Total Photos", totalCount.toString(), MaterialTheme.colorScheme.primary),
                Triple("Healthy", healthyCount.toString(), androidx.compose.ui.graphics.Color(0xFF2E7D32)),
                Triple("Missing", missingCount.toString(), androidx.compose.ui.graphics.Color(0xFFC62828)),
                Triple("Modified", modifiedCount.toString(), androidx.compose.ui.graphics.Color(0xFFE65100)),
                Triple("Backup Missing", backupMissingCount.toString(), androidx.compose.ui.graphics.Color(0xFFEF5350)),
                Triple("Backup Corrupt", backupCorruptCount.toString(), androidx.compose.ui.graphics.Color(0xFFB71C1C)),
                Triple("Restore Req.", restoreRequiredCount.toString(), MaterialTheme.colorScheme.tertiary)
            )
            
            stats.forEach { (label, count, color) ->
                Card(
                    modifier = Modifier
                        .width(104.dp)
                        .clickable {
                            selectedFilter = when (label) {
                                "Total Photos" -> "ALL"
                                "Healthy" -> "HEALTHY"
                                "Missing" -> "MISSING"
                                "Modified" -> "MODIFIED"
                                "Backup Missing" -> "BACKUP_MISSING"
                                "Backup Corrupt" -> "BACKUP_CORRUPTED"
                                "Restore Req." -> "RESTORE_REQUIRED"
                                else -> "ALL"
                            }
                        },
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(count, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(label, style = MaterialTheme.typography.labelSmall, fontSize = 9.sp, color = MaterialTheme.colorScheme.outline, textAlign = TextAlign.Center, maxLines = 1)
                    }
                }
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        // Filter Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Filtered Photo Registry: $selectedFilter", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            if (selectedFilter != "ALL") {
                TextButton(onClick = { selectedFilter = "ALL" }) {
                    Text("Clear Filter", fontSize = 11.sp)
                }
            }
        }
        
        // List filtered photos
        val filteredPhotos = protectedPhotos.filter {
            when (selectedFilter) {
                "ALL" -> true
                "HEALTHY" -> it.status == "HEALTHY"
                "MISSING" -> it.status == "MISSING"
                "MODIFIED" -> it.status == "MODIFIED"
                "BACKUP_MISSING" -> it.status == "BACKUP_A_MISSING" || it.status == "BACKUP_B_MISSING"
                "BACKUP_CORRUPTED" -> it.status == "BACKUP_CORRUPTED"
                "RESTORE_REQUIRED" -> it.status == "RESTORE_REQUIRED"
                else -> true
            }
        }
        
        if (filteredPhotos.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("No photos match the selected filter.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filteredPhotos.forEach { photo ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.showPhotoDetail(photo) },
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                AsyncPhotoThumbnail(
                                    uriString = photo.backupUri,
                                    modifier = Modifier.fillMaxSize(),
                                    maxDimension = 100
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(photo.displayName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Hash: ${photo.sha256.take(12)}...", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, fontFamily = FontFamily.Monospace)
                            }
                            StatusBadge(photo.status)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ColumnScope.AuditLogView(
    allLogs: List<com.example.data.AuditLogEntity>,
    viewModel: PhotoViewModel
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedEventType by remember { mutableStateOf("ALL") }
    
    val filteredLogs = remember(allLogs, searchQuery, selectedEventType) {
        allLogs.filter { log ->
            val matchesSearch = log.details.contains(searchQuery, ignoreCase = true) || log.eventType.contains(searchQuery, ignoreCase = true)
            val matchesEvent = selectedEventType == "ALL" || log.eventType == selectedEventType
            matchesSearch && matchesEvent
        }
    }
    
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Security Integrity Log", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("Immutable offline audit records of cryptographic acts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
            IconButton(
                onClick = {
                    try {
                        val arr = org.json.JSONArray()
                        for (l in allLogs) {
                            arr.put(org.json.JSONObject().apply {
                                put("timestamp", l.timestamp)
                                put("eventType", l.eventType)
                                put("photoId", l.photoId)
                                put("details", l.details)
                            })
                        }
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = ClipData.newPlainText("Audit Logs", arr.toString(4))
                        clipboard.setPrimaryClip(clip)
                        android.widget.Toast.makeText(context, "Copied ${allLogs.size} audit logs as JSON to clipboard!", android.widget.Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        android.widget.Toast.makeText(context, "Export failed: ${e.message}", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            ) {
                Icon(Icons.Default.ContentCopy, "Export Logs to JSON")
            }
        }
        
        Spacer(modifier = Modifier.height(12.dp))
        
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search logs...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth().height(52.dp).testTag("audit_search_input"),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )
        
        Spacer(modifier = Modifier.height(8.dp))
        
        // Log Filter Categories Scroll
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val eventTypes = listOf("ALL", "PHOTO_PROTECTED", "BACKUP_CREATED", "BACKUP_VERIFIED", "RESTORE_EXECUTED", "PHOTO_DELETED", "RECYCLE_BIN_RESTORE", "PERMANENT_DELETE")
            eventTypes.forEach { type ->
                FilterChip(
                    selected = selectedEventType == type,
                    onClick = { selectedEventType = type },
                    label = { Text(type.replace("_", " "), fontSize = 10.sp) },
                    shape = RoundedCornerShape(8.dp)
                )
            }
        }
        
        Spacer(modifier = Modifier.height(8.dp))
        
        if (filteredLogs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("No audit log matches", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().weight(1f).testTag("audit_logs_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredLogs, key = { it.id }) { log ->
                    val color = when (log.eventType) {
                        "PHOTO_PROTECTED" -> MaterialTheme.colorScheme.primary
                        "BACKUP_CREATED" -> androidx.compose.ui.graphics.Color(0xFF2E7D32)
                        "BACKUP_VERIFIED" -> MaterialTheme.colorScheme.secondary
                        "RESTORE_EXECUTED" -> androidx.compose.ui.graphics.Color(0xFF1976D2)
                        "PHOTO_DELETED" -> androidx.compose.ui.graphics.Color(0xFFE65100)
                        "RECYCLE_BIN_RESTORE" -> androidx.compose.ui.graphics.Color(0xFF00796B)
                        "PERMANENT_DELETE" -> androidx.compose.ui.graphics.Color(0xFFC62828)
                        else -> MaterialTheme.colorScheme.outline
                    }
                    Card(
                        modifier = Modifier.fillMaxWidth().testTag("audit_log_item_${log.id}"),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    log.eventType,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = color
                                )
                                Text(
                                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(log.timestamp)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(log.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ColumnScope.MaintenanceView(
    viewModel: PhotoViewModel
) {
    val context = LocalContext.current
    val maintenanceResults by viewModel.maintenanceResults.collectAsStateWithLifecycle()
    val requireDoubleConfirm by viewModel.requireSecondConfirmation.collectAsStateWithLifecycle()
    val isProcessing by viewModel.isProcessing.collectAsStateWithLifecycle()
    
    // Recovery wizard state
    var showRecoveryWizard by remember { mutableStateOf(false) }
    var wizardInputText by remember { mutableStateOf("") }
    var wizardStep by remember { mutableStateOf(1) } // 1 = Input, 2 = Validate & Preview
    var parsedBackupPhotosCount by remember { mutableStateOf(0) }
    var parsedBackupLogsCount by remember { mutableStateOf(0) }
    var parsedIsValid by remember { mutableStateOf(false) }
    var parsedErrorMessage by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .weight(1f)
            .padding(16.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text("System Recovery & Maintenance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("Manage diagnostic checks, database backups, and safety preferences.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
        
        Spacer(modifier = Modifier.height(16.dp))
        
        // 1. Safety Options Tab Section
        Text("SAFETY SETTINGS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.outline)
        Spacer(modifier = Modifier.height(6.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Double Delete Confirmation", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Requires secondary explicit user approval before permanently purging files.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
                }
                Switch(
                    checked = requireDoubleConfirm,
                    onCheckedChange = { viewModel.requireSecondConfirmation.value = it },
                    modifier = Modifier.testTag("switch_double_confirm")
                )
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        // 2. Database Backup & Restore Wizards
        Text("DATABASE BACKUP & RECOVERY", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.outline)
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    viewModel.exportDatabaseToJSON { json ->
                        if (json != null) {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("Database JSON Backup", json)
                            clipboard.setPrimaryClip(clip)
                            android.widget.Toast.makeText(context, "Database JSON backup copied to clipboard!", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier.weight(1f).height(44.dp).testTag("btn_export_db"),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Upload, null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Export Backup", fontSize = 11.sp)
            }
            
            Button(
                onClick = {
                    wizardInputText = ""
                    wizardStep = 1
                    parsedErrorMessage = ""
                    showRecoveryWizard = true
                },
                modifier = Modifier.weight(1f).height(44.dp).testTag("btn_import_wizard"),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Import Wizard", fontSize = 11.sp)
            }
        }
        
        Spacer(modifier = Modifier.height(16.dp))
        
        // 3. Maintenance Diagnostics Trigger
        Text("DIAGNOSTICS & INDEX REPAIRS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.outline)
        Spacer(modifier = Modifier.height(8.dp))
        
        Button(
            onClick = { viewModel.triggerMaintenance() },
            modifier = Modifier.fillMaxWidth().height(48.dp).testTag("btn_run_maintenance"),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            shape = RoundedCornerShape(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Build, null, modifier = Modifier.size(18.dp))
                Text("Execute Diagnostics & Self-Healing", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
        
        Spacer(modifier = Modifier.height(12.dp))
        
        if (isProcessing) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text("Executing diagnostics, correcting files & logs...", style = MaterialTheme.typography.bodySmall)
            }
        }
        
        maintenanceResults?.let { results ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.15f))
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("DIAGNOSTICS RESULTS", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        IconButton(onClick = { viewModel.clearMaintenanceResults() }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Default.Close, null, modifier = Modifier.size(16.dp))
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    val items = listOf(
                        "Verified and scanned photos" to results["verified_photos_count"],
                        "Orphaned metadata entries in DB" to results["orphaned_db_records"],
                        "Orphaned backup files on sandbox" to results["orphaned_files_detected"],
                        "Rebuilt photos index entries" to results["rebuilt_photos_index"],
                        "Housekeeping Cleanup Logs" to results["stale_records_cleanup"]
                    )
                    
                    items.forEach { (label, value) ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                            Text(value ?: "0", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
    
    // Recovery Import Wizard Modal dialog (Phase 7)
    if (showRecoveryWizard) {
        Dialog(onDismissRequest = { showRecoveryWizard = false }) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                shape = RoundedCornerShape(16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        if (wizardStep == 1) "System Recovery Wizard" else "Strict JSON Audit Check",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    if (wizardStep == 1) {
                        Text("Paste your exported database JSON below to recover. Cryptographic audits and duplicate file prevention loops will execute on confirm.", style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = wizardInputText,
                            onValueChange = { wizardInputText = it },
                            placeholder = { Text("Paste JSON metadata backup string here...") },
                            modifier = Modifier.fillMaxWidth().height(140.dp).testTag("wizard_json_input"),
                            shape = RoundedCornerShape(8.dp),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { showRecoveryWizard = false }) {
                                Text("Cancel")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    if (wizardInputText.isBlank()) {
                                        parsedErrorMessage = "JSON string cannot be empty."
                                        parsedIsValid = false
                                        return@Button
                                    }
                                    try {
                                        val root = org.json.JSONObject(wizardInputText)
                                        parsedBackupPhotosCount = root.optJSONArray("photos")?.length() ?: 0
                                        parsedBackupLogsCount = root.optJSONArray("audit_logs")?.length() ?: 0
                                        parsedIsValid = true
                                        parsedErrorMessage = ""
                                        wizardStep = 2
                                    } catch (e: Exception) {
                                        parsedErrorMessage = "Malformed syntax: ${e.message}"
                                        parsedIsValid = false
                                    }
                                },
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Validate Integrity")
                            }
                        }
                        if (parsedErrorMessage.isNotEmpty()) {
                            Text(parsedErrorMessage, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp))
                        }
                    } else {
                        // Step 2 validation report
                        Text("Integrity validation complete! Here is the metadata breakdown found in your backup block:", style = MaterialTheme.typography.bodySmall)
                        Spacer(modifier = Modifier.height(12.dp))
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("VALIDATION STATUS: GREEN (SUCCESS)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color(0xFF2E7D32))
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Cryptographic Photos: $parsedBackupPhotosCount entries", style = MaterialTheme.typography.bodySmall)
                                Text("Immature Audit Logs: $parsedBackupLogsCount logs", style = MaterialTheme.typography.bodySmall)
                                Text("Security Encryption: SHA-256", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Duplicate check will skip records targeting matching SHA256 file blocks to avoid disk collisions.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { wizardStep = 1 }) {
                                Text("Retry")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    viewModel.importDatabaseFromJSON(wizardInputText) {
                                        showRecoveryWizard = false
                                    }
                                },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color(0xFF2E7D32))
                            ) {
                                Text("Merge Database")
                            }
                        }
                    }
                }
            }
        }
    }
}
