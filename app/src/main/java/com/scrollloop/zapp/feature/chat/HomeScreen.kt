package com.scrollloop.zapp.feature.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DonutLarge
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.scrollloop.zapp.core.model.Announcement
import com.scrollloop.zapp.core.theme.ZappEmerald

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenChat: (conversationId: String) -> Unit,
    onOpenContacts: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenQr: () -> Unit,
    statusContent: @Composable () -> Unit = {},
    callsContent: @Composable () -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var actionTarget by remember { mutableStateOf<ConversationItem?>(null) }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearError()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (uiState.showArchivedSection) {
                TopAppBar(
                    title = {
                        Text(
                            text = "Archived",
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { viewModel.setShowArchivedView(false) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            } else {
                TopAppBar(
                    title = {
                        Text(
                            text = when (uiState.selectedNavTab) {
                                HomeNavTab.CHATS -> "Zapp"
                                HomeNavTab.STATUS -> "Updates"
                                HomeNavTab.CALLS -> "Calls"
                            },
                            fontWeight = FontWeight.Bold,
                            color = ZappEmerald
                        )
                    },
                    actions = {
                        if (uiState.selectedNavTab == HomeNavTab.CHATS) {
                            IconButton(onClick = { viewModel.setSearchActive(!uiState.isSearchActive) }) {
                                Icon(Icons.Default.Search, contentDescription = "Search chats")
                            }
                        }
                        IconButton(onClick = onOpenQr) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = "Scan QR")
                        }
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        },
        floatingActionButton = {
            if (uiState.selectedNavTab == HomeNavTab.CHATS && !uiState.showArchivedSection) {
                FloatingActionButton(
                    onClick = onOpenContacts,
                    containerColor = ZappEmerald,
                    contentColor = Color.White
                ) {
                    Icon(Icons.Default.AddComment, contentDescription = "New chat")
                }
            }
        },
        bottomBar = {
            if (!uiState.showArchivedSection) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    NavigationBarItem(
                        selected = uiState.selectedNavTab == HomeNavTab.CHATS,
                        onClick = { viewModel.selectNavTab(HomeNavTab.CHATS) },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (uiState.totalUnreadChatsCount > 0) {
                                        Badge(containerColor = ZappEmerald) {
                                            Text(
                                                text = uiState.totalUnreadChatsCount.toString(),
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = "Chats")
                            }
                        },
                        label = { Text("Chats") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ZappEmerald,
                            selectedTextColor = ZappEmerald,
                            indicatorColor = ZappEmerald.copy(alpha = 0.14f)
                        )
                    )
                    NavigationBarItem(
                        selected = uiState.selectedNavTab == HomeNavTab.STATUS,
                        onClick = { viewModel.selectNavTab(HomeNavTab.STATUS) },
                        icon = {
                            Icon(Icons.Default.DonutLarge, contentDescription = "Status")
                        },
                        label = { Text("Status") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ZappEmerald,
                            selectedTextColor = ZappEmerald,
                            indicatorColor = ZappEmerald.copy(alpha = 0.14f)
                        )
                    )
                    NavigationBarItem(
                        selected = uiState.selectedNavTab == HomeNavTab.CALLS,
                        onClick = { viewModel.selectNavTab(HomeNavTab.CALLS) },
                        icon = {
                            Icon(Icons.Default.Call, contentDescription = "Calls")
                        },
                        label = { Text("Calls") },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = ZappEmerald,
                            selectedTextColor = ZappEmerald,
                            indicatorColor = ZappEmerald.copy(alpha = 0.14f)
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                uiState.showArchivedSection -> {
                    ArchivedConversationsList(
                        items = uiState.filteredArchivedConversations,
                        onOpenChat = onOpenChat,
                        onLongPress = { actionTarget = it }
                    )
                }

                uiState.selectedNavTab == HomeNavTab.STATUS -> {
                    statusContent()
                }

                uiState.selectedNavTab == HomeNavTab.CALLS -> {
                    callsContent()
                }

                else -> {
                    ChatsTabContent(
                        uiState = uiState,
                        onSearchQueryChange = viewModel::onSearchQueryChange,
                        onCloseSearch = { viewModel.setSearchActive(false) },
                        onSelectFilter = viewModel::selectFilter,
                        onDismissAnnouncement = viewModel::dismissAnnouncement,
                        onToggleArchivedExpanded = viewModel::toggleArchivedExpanded,
                        onOpenDedicatedArchived = { viewModel.setShowArchivedView(true) },
                        onOpenChat = onOpenChat,
                        onLongPress = { actionTarget = it }
                    )
                }
            }
        }
    }

    actionTarget?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { actionTarget = null }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    text = target.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                )
                HorizontalDivider()

                SheetActionRow(
                    icon = Icons.Default.PushPin,
                    label = if (target.isPinned) "Unpin chat" else "Pin chat",
                    onClick = {
                        viewModel.togglePin(target.id, target.isPinned)
                        actionTarget = null
                    }
                )
                SheetActionRow(
                    icon = if (target.isMuted) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                    label = if (target.isMuted) "Unmute notifications" else "Mute notifications (8h)",
                    onClick = {
                        viewModel.toggleMute(target.id, target.isMuted)
                        actionTarget = null
                    }
                )
                SheetActionRow(
                    icon = if (target.isArchived) Icons.Default.Unarchive else Icons.Default.Archive,
                    label = if (target.isArchived) "Unarchive chat" else "Archive chat",
                    onClick = {
                        viewModel.toggleArchive(target.id, target.isArchived)
                        actionTarget = null
                    }
                )
            }
        }
    }
}

@Composable
private fun ChatsTabContent(
    uiState: HomeUiState,
    onSearchQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onSelectFilter: (ChatFilterTab) -> Unit,
    onDismissAnnouncement: () -> Unit,
    onToggleArchivedExpanded: () -> Unit,
    onOpenDedicatedArchived: () -> Unit,
    onOpenChat: (String) -> Unit,
    onLongPress: (ConversationItem) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        AnimatedVisibility(visible = uiState.isSearchActive) {
            OutlinedTextField(
                value = uiState.searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search chats...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = onCloseSearch) {
                        Icon(Icons.Default.Close, contentDescription = "Close search")
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        if (!uiState.isAnnouncementDismissed && uiState.activeAnnouncement != null) {
            AnnouncementBannerCard(
                announcement = uiState.activeAnnouncement,
                onDismiss = onDismissAnnouncement
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(ChatFilterTab.entries) { filter ->
                val selected = uiState.selectedFilter == filter
                FilterChip(
                    selected = selected,
                    onClick = { onSelectFilter(filter) },
                    label = { Text(filter.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ZappEmerald.copy(alpha = 0.16f),
                        selectedLabelColor = ZappEmerald
                    )
                )
            }
        }

        if (uiState.isLoading && uiState.conversations.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = ZappEmerald)
            }
        } else {
            val archived = uiState.archivedConversations
            val active = uiState.activeConversations

            LazyColumn(modifier = Modifier.fillMaxSize()) {
                if (archived.isNotEmpty() && uiState.selectedFilter == ChatFilterTab.ALL) {
                    item(key = "archived_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleArchivedExpanded() }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(ZappEmerald.copy(alpha = 0.12f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Archive,
                                        contentDescription = null,
                                        tint = ZappEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Text(
                                    text = "Archived (${archived.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "View all",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ZappEmerald,
                                    modifier = Modifier
                                        .clickable { onOpenDedicatedArchived() }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                                Icon(
                                    imageVector = if (uiState.isArchivedExpanded) {
                                        Icons.Default.ExpandLess
                                    } else {
                                        Icons.Default.ExpandMore
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (uiState.isArchivedExpanded) {
                        items(archived, key = { "arch_${it.id}" }) { item ->
                            ConversationRow(
                                item = item,
                                onClick = { onOpenChat(item.id) },
                                onLongClick = { onLongPress(item) }
                            )
                        }
                        item { HorizontalDivider() }
                    }
                }

                if (active.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(36.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (uiState.searchQuery.isNotBlank()) {
                                    "No conversations match your search."
                                } else {
                                    "No chats yet. Tap the message button to start a conversation."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    items(active, key = { it.id }) { item ->
                        ConversationRow(
                            item = item,
                            onClick = { onOpenChat(item.id) },
                            onLongClick = { onLongPress(item) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArchivedConversationsList(
    items: List<ConversationItem>,
    onOpenChat: (String) -> Unit,
    onLongPress: (ConversationItem) -> Unit
) {
    if (items.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "No archived chats",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items, key = { it.id }) { item ->
                ConversationRow(
                    item = item,
                    onClick = { onOpenChat(item.id) },
                    onLongClick = { onLongPress(item) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(
    item: ConversationItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!item.avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.avatarUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
            )
        } else {
            val initial = item.title.trim().take(1).uppercase().ifEmpty { "Z" }
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(ZappEmerald.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = initial,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = ZappEmerald
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (item.isVerified) {
                        Icon(
                            imageVector = Icons.Default.Verified,
                            contentDescription = "Verified",
                            tint = ZappEmerald,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = ChatFormatters.formatListTimestamp(item.lastMessageAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.unreadCount > 0) ZappEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(3.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.lastMessagePreview ?: "Tap to start chatting",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (item.isMuted) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = "Muted",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    if (item.isPinned) {
                        Icon(
                            imageVector = Icons.Default.PushPin,
                            contentDescription = "Pinned",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    if (item.unreadCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(ZappEmerald)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.unreadCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AnnouncementBannerCard(
    announcement: Announcement,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = ZappEmerald.copy(alpha = 0.12f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Campaign,
                contentDescription = null,
                tint = ZappEmerald
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = announcement.title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = ZappEmerald
                )
                Text(
                    text = announcement.body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss",
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    }
}
