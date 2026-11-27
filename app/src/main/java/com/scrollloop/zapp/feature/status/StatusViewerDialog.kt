package com.scrollloop.zapp.feature.status

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.scrollloop.zapp.core.model.StatusRow
import com.scrollloop.zapp.core.theme.ZappEmerald
import kotlinx.coroutines.delay
import java.time.Instant

private const val STORY_DURATION_MS = 6000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatusViewerDialog(
    statuses: List<StatusItem>,
    initialIndex: Int = 0,
    currentUserId: String,
    viewers: List<StatusViewerItem> = emptyList(),
    isLoadingViewers: Boolean = false,
    onDismiss: () -> Unit,
    onStatusViewed: (String) -> Unit,
    onRequestViewers: (String) -> Unit,
    onDeleteStatus: (StatusRow) -> Unit,
    onSendReply: (StatusItem, String) -> Unit
) {
    if (statuses.isEmpty()) return

    var index by remember(statuses) {
        mutableIntStateOf(initialIndex.coerceIn(0, statuses.lastIndex))
    }
    var progress by remember { mutableFloatStateOf(0f) }
    var paused by remember { mutableStateOf(false) }
    var viewersSheetOpen by remember { mutableStateOf(false) }
    var replyText by remember { mutableStateOf("") }
    val recordedIds = remember { mutableSetOf<String>() }

    val activeItem = statuses.getOrNull(index) ?: return
    val activeRow = activeItem.row
    val author = activeItem.author
    val isOwn = activeRow.userId == currentUserId
    val authorName = if (isOwn) {
        "My Status"
    } else {
        author?.displayName?.ifBlank { author.username } ?: author?.username ?: "Zapp User"
    }

    val goNext: () -> Unit = {
        if (index < statuses.lastIndex) {
            index += 1
            progress = 0f
            viewersSheetOpen = false
        } else {
            onDismiss()
        }
    }
    val goPrev: () -> Unit = {
        if (index > 0) {
            index -= 1
            progress = 0f
            viewersSheetOpen = false
        } else {
            progress = 0f
        }
    }

    LaunchedEffect(activeRow.id, isOwn) {
        if (!isOwn && recordedIds.add(activeRow.id)) {
            onStatusViewed(activeRow.id)
        }
    }

    // Auto-advance timer for text and image stories
    LaunchedEffect(activeRow.id, paused, viewersSheetOpen, replyText.isNotEmpty()) {
        if (activeRow.kind == "video") return@LaunchedEffect
        val tickMs = 50L
        val step = tickMs.toFloat() / STORY_DURATION_MS.toFloat()
        while (progress < 1f) {
            if (!paused && !viewersSheetOpen && replyText.isEmpty()) {
                val next = progress + step
                if (next >= 1f) {
                    progress = 1f
                    goNext()
                    break
                } else {
                    progress = next
                }
            }
            delay(tickMs)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .imePadding()
        ) {
            // Story Content Canvas + Hold-to-Pause + Left/Right Tap Navigation
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(activeRow.id, index) {
                        detectTapGestures(
                            onPress = {
                                paused = true
                                tryAwaitRelease()
                                paused = false
                            },
                            onTap = { offset ->
                                val width = size.width.toFloat().coerceAtLeast(1f)
                                if (offset.x < width * 0.28f) {
                                    goPrev()
                                } else {
                                    goNext()
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                when (activeRow.kind) {
                    "text" -> {
                        val bgColor = parseHexColorOrDefault(activeRow.backgroundColor, ZappEmerald)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(bgColor)
                                .padding(horizontal = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = activeRow.content.orEmpty(),
                                color = Color.White,
                                fontSize = 26.sp,
                                lineHeight = 34.sp,
                                textAlign = TextAlign.Center,
                                fontFamily = fontFamilyForStyle(activeRow.fontStyle),
                                fontWeight = if (activeRow.fontStyle == "bold") FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                    "video" -> {
                        val url = activeRow.mediaUrl
                        if (!url.isNullOrBlank()) {
                            StatusVideoPlayer(
                                url = url,
                                paused = paused || viewersSheetOpen || replyText.isNotEmpty(),
                                onProgress = { progress = it },
                                onEnded = goNext
                            )
                        }
                    }
                    else -> {
                        val url = activeRow.mediaUrl
                        if (!url.isNullOrBlank()) {
                            AsyncImage(
                                model = url,
                                contentDescription = activeRow.content ?: "Status image",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                // Caption overlay for photo/video statuses
                if (activeRow.kind != "text" && !activeRow.content.isNullOrBlank()) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 24.dp, vertical = 92.dp)
                    ) {
                        Text(
                            text = activeRow.content,
                            color = Color.White,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            // Top Segmented Progress Bars & Author Header
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)
                        )
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    statuses.forEachIndexed { idx, _ ->
                        val fill = when {
                            idx < index -> 1f
                            idx == index -> progress.coerceIn(0f, 1f)
                            else -> 0f
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.32f))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(fill)
                                    .background(Color.White)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        SmallAvatarCircle(
                            avatarUrl = author?.avatarUrl,
                            name = authorName
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = authorName,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (author?.isVerified == true) {
                                    Icon(
                                        imageVector = Icons.Default.Verified,
                                        contentDescription = "Verified",
                                        tint = Color(0xFF1D9BF0),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Text(
                                text = formatRelativeTime(activeRow.createdAt),
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isOwn) {
                            IconButton(onClick = { onDeleteStatus(activeRow) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete status",
                                    tint = Color.White
                                )
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = Color.White
                            )
                        }
                    }
                }
            }

            // Bottom Footer: Viewers pill (own) OR Reply input bar (others)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                if (isOwn) {
                    Surface(
                        color = Color.White.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.clickable {
                            viewersSheetOpen = true
                            onRequestViewers(activeRow.id)
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = "Viewers",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "${activeRow.viewCount} ${if (activeRow.viewCount == 1) "view" else "views"}",
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp
                            )
                        }
                    }
                } else if (author?.isSystemAccount != true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = replyText,
                            onValueChange = { replyText = it },
                            placeholder = {
                                Text(
                                    text = "Reply to status...",
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 14.sp
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = ZappEmerald,
                                unfocusedBorderColor = Color.White.copy(alpha = 0.3f),
                                focusedContainerColor = Color.White.copy(alpha = 0.12f),
                                unfocusedContainerColor = Color.White.copy(alpha = 0.10f)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                val text = replyText.trim()
                                if (text.isNotEmpty()) {
                                    replyText = ""
                                    onSendReply(activeItem, text)
                                }
                            },
                            enabled = replyText.isNotBlank(),
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(
                                    if (replyText.isNotBlank()) ZappEmerald else ZappEmerald.copy(alpha = 0.4f)
                                )
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send reply",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // Viewers Sheet for own statuses
            if (viewersSheetOpen && isOwn) {
                ModalBottomSheet(
                    onDismissRequest = { viewersSheetOpen = false },
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 420.dp)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = null,
                                tint = ZappEmerald,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Viewed by ${activeRow.viewCount}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        HorizontalDivider()

                        if (isLoadingViewers) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = ZappEmerald, modifier = Modifier.size(28.dp))
                            }
                        } else if (viewers.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "No views yet",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        } else {
                            LazyColumn {
                                items(viewers, key = { it.view.viewerId }) { item ->
                                    val vName = item.viewer?.displayName?.ifBlank { item.viewer.username }
                                        ?: item.viewer?.username
                                        ?: "User"
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        SmallAvatarCircle(
                                            avatarUrl = item.viewer?.avatarUrl,
                                            name = vName
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = vName,
                                                fontWeight = FontWeight.Medium,
                                                fontSize = 14.sp
                                            )
                                            item.viewer?.username?.let { uname ->
                                                Text(
                                                    text = "@$uname",
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Text(
                                            text = formatRelativeTime(item.view.viewedAt),
                                            fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusVideoPlayer(
    url: String,
    paused: Boolean,
    onProgress: (Float) -> Unit,
    onEnded: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }

    LaunchedEffect(paused) {
        player.playWhenReady = !paused
    }

    LaunchedEffect(player) {
        while (true) {
            val dur = player.duration
            if (dur > 0L) {
                onProgress((player.currentPosition.toFloat() / dur.toFloat()).coerceIn(0f, 1f))
            }
            delay(50L)
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    onEnded()
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                this.player = player
            }
        }
    )
}

@Composable
private fun SmallAvatarCircle(avatarUrl: String?, name: String) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(ZappEmerald.copy(alpha = 0.25f)),
        contentAlignment = Alignment.Center
    ) {
        if (!avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "Z"
            Text(
                text = initial,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }
    }
}

private fun parseHexColorOrDefault(hex: String?, fallback: Color): Color {
    if (hex.isNullOrBlank()) return fallback
    return runCatching {
        Color(android.graphics.Color.parseColor(hex.trim()))
    }.getOrDefault(fallback)
}

private fun fontFamilyForStyle(style: String?): FontFamily = when (style) {
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    else -> FontFamily.SansSerif
}

private fun formatRelativeTime(iso: String): String {
    return runCatching {
        val diffSec = ((System.currentTimeMillis() - Instant.parse(iso).toEpochMilli()) / 1000L)
            .coerceAtLeast(0L)
        when {
            diffSec < 60L -> "Just now"
            diffSec < 3600L -> "${diffSec / 60L}m ago"
            else -> "${diffSec / 3600L}h ago"
        }
    }.getOrDefault("")
}
