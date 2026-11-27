package com.scrollloop.zapp.feature.status

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.scrollloop.zapp.core.theme.ZappEmerald
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val STATUS_BG_COLORS = listOf(
    "#00A884",
    "#075E54",
    "#1D4ED8",
    "#7C3AED",
    "#DB2777",
    "#EA580C",
    "#334155"
)

private val FONT_OPTIONS = listOf("sans", "serif", "mono", "bold")

@Composable
fun StatusScreen(
    onOpenConversation: (String) -> Unit = {},
    viewModel: StatusViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    var showTextCreator by remember { mutableStateOf(false) }
    var pendingMediaUri by remember { mutableStateOf<Uri?>(null) }
    var pendingMediaIsVideo by remember { mutableStateOf(false) }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            val mime = context.contentResolver.getType(uri).orEmpty()
            pendingMediaIsVideo = mime.startsWith("video/")
            pendingMediaUri = uri
        }
    }

    LaunchedEffect(Unit) {
        viewModel.loadStatuses(silent = true)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // My Status Header Card
        MyStatusCard(
            avatarUrl = uiState.currentProfile?.avatarUrl,
            name = uiState.currentProfile?.displayName?.ifBlank { uiState.currentProfile?.username }
                ?: "My Status",
            myStatuses = uiState.myStatuses,
            onViewOrCreate = {
                if (uiState.myStatuses.isNotEmpty()) {
                    viewModel.openViewer(uiState.myStatuses, 0)
                } else {
                    showTextCreator = true
                }
            },
            onCreateText = { showTextCreator = true },
            onPickMedia = {
                mediaPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            }
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.14f))

        if (uiState.isLoading && uiState.recentUpdates.isEmpty() && uiState.viewedUpdates.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = ZappEmerald)
            }
        } else if (uiState.recentUpdates.isEmpty() && uiState.viewedUpdates.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.Circle,
                        contentDescription = null,
                        tint = ZappEmerald.copy(alpha = 0.35f),
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "No status updates yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "24-hour photo, video, and text updates appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (uiState.recentUpdates.isNotEmpty()) {
                    item(key = "header_recent") {
                        SectionHeader("Recent updates")
                    }
                    items(uiState.recentUpdates, key = { "recent_${it.author.id}" }) { bucket ->
                        StatusBucketRow(
                            bucket = bucket,
                            onClick = {
                                val firstUnviewed = bucket.statuses.indexOfFirst { !it.hasViewed }
                                    .takeIf { it >= 0 } ?: 0
                                viewModel.openViewer(bucket.statuses, firstUnviewed)
                            }
                        )
                    }
                }

                if (uiState.viewedUpdates.isNotEmpty()) {
                    item(key = "header_viewed") {
                        SectionHeader("Viewed updates")
                    }
                    items(uiState.viewedUpdates, key = { "viewed_${it.author.id}" }) { bucket ->
                        StatusBucketRow(
                            bucket = bucket,
                            onClick = { viewModel.openViewer(bucket.statuses, 0) }
                        )
                    }
                }
            }
        }
    }

    val canPostPublic = uiState.visibilityMode == "everyone_public" ||
        (uiState.visibilityMode == "verified_public" &&
            (uiState.currentProfile?.isVerified == true ||
                uiState.currentProfile?.canPostPublicStatus == true))

    if (showTextCreator) {
        TextStatusCreatorDialog(
            isPosting = uiState.isPosting,
            canPostPublic = canPostPublic,
            expiryHours = uiState.expiryHours,
            onDismiss = { if (!uiState.isPosting) showTextCreator = false },
            onPublish = { text, colorHex, fontStyle, scope ->
                viewModel.createTextStatus(
                    content = text,
                    backgroundColor = colorHex,
                    fontStyle = fontStyle,
                    visibilityScope = scope,
                    onSuccess = { showTextCreator = false }
                )
            }
        )
    }

    pendingMediaUri?.let { uri ->
        MediaCaptionDialog(
            isVideo = pendingMediaIsVideo,
            isPosting = uiState.isPosting,
            canPostPublic = canPostPublic,
            onDismiss = { if (!uiState.isPosting) pendingMediaUri = null },
            onPublish = { caption, scope ->
                viewModel.createMediaStatus(
                    uri = uri,
                    isVideo = pendingMediaIsVideo,
                    caption = caption,
                    visibilityScope = scope,
                    onSuccess = { pendingMediaUri = null }
                )
            }
        )
    }

    if (uiState.viewerStatuses.isNotEmpty()) {
        StatusViewerDialog(
            statuses = uiState.viewerStatuses,
            initialIndex = uiState.viewerInitialIndex,
            currentUserId = uiState.currentUserId,
            viewers = uiState.viewers,
            isLoadingViewers = uiState.isLoadingViewers,
            onDismiss = { viewModel.closeViewer() },
            onStatusViewed = { statusId -> viewModel.recordView(statusId) },
            onRequestViewers = { statusId -> viewModel.loadViewers(statusId) },
            onDeleteStatus = { status -> viewModel.deleteStatus(status) },
            onSendReply = { item, text ->
                viewModel.sendReply(item, text, onOpenConversation)
            }
        )
    }
}

@Composable
private fun MyStatusCard(
    avatarUrl: String?,
    name: String,
    myStatuses: List<StatusItem>,
    onViewOrCreate: () -> Unit,
    onCreateText: () -> Unit,
    onPickMedia: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onViewOrCreate)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            if (myStatuses.isNotEmpty()) {
                SegmentedStatusRing(
                    segmentColors = myStatuses.map { ZappEmerald },
                    modifier = Modifier.fillMaxSize()
                )
            }
            AvatarImageCircle(
                avatarUrl = avatarUrl,
                name = name,
                sizeDp = 48
            )
            if (myStatuses.isEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(ZappEmerald)
                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Add status",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "My Status",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = if (myStatuses.isNotEmpty()) {
                    val count = myStatuses.size
                    "$count active ${if (count == 1) "update" else "updates"} • Tap to view"
                } else {
                    "Tap to add status update"
                },
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCreateText) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "Create text status",
                    tint = ZappEmerald
                )
            }
            IconButton(onClick = onPickMedia) {
                Icon(
                    imageVector = Icons.Default.CameraAlt,
                    contentDescription = "Add photo or video status",
                    tint = ZappEmerald
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun StatusBucketRow(
    bucket: StatusBucket,
    onClick: () -> Unit
) {
    val displayName = bucket.author.displayName.ifBlank { bucket.author.username }
    val segmentColors = bucket.statuses.map { item ->
        if (item.hasViewed) Color(0xFF8696A0) else ZappEmerald
    }
    val latestContent = bucket.statuses.lastOrNull()?.row?.content

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            SegmentedStatusRing(
                segmentColors = segmentColors,
                modifier = Modifier.fillMaxSize()
            )
            AvatarImageCircle(
                avatarUrl = bucket.author.avatarUrl,
                name = displayName,
                sizeDp = 46
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = displayName,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (bucket.author.isVerified) {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = "Verified",
                        tint = Color(0xFF1D9BF0),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = buildString {
                    append(formatShortTime(bucket.latestAt))
                    if (!latestContent.isNullOrBlank()) {
                        append(" • ")
                        append(latestContent)
                    }
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SegmentedStatusRing(
    segmentColors: List<Color>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val count = segmentColors.size.coerceAtLeast(1)
        val strokeWidth = 2.6.dp.toPx()
        val gapDegrees = if (count == 1) 0f else 10f
        val totalSweep = 360f - (gapDegrees * count)
        val segmentSweep = (totalSweep / count).coerceAtLeast(4f)
        val startOffset = -90f + (gapDegrees / 2f)

        segmentColors.forEachIndexed { idx, color ->
            val startAngle = startOffset + idx * (segmentSweep + gapDegrees)
            drawArc(
                color = color,
                startAngle = startAngle,
                sweepAngle = segmentSweep,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
private fun AvatarImageCircle(
    avatarUrl: String?,
    name: String,
    sizeDp: Int
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(ZappEmerald.copy(alpha = 0.2f)),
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
                color = ZappEmerald,
                fontWeight = FontWeight.Bold,
                fontSize = (sizeDp / 3).sp
            )
        }
    }
}

@Composable
private fun TextStatusCreatorDialog(
    isPosting: Boolean,
    canPostPublic: Boolean,
    expiryHours: Int,
    onDismiss: () -> Unit,
    onPublish: (text: String, colorHex: String, fontStyle: String, scope: String) -> Unit
) {
    var text by remember { mutableStateOf("") }
    var selectedColor by remember { mutableStateOf(STATUS_BG_COLORS.first()) }
    var selectedFont by remember { mutableStateOf("sans") }
    var scope by remember { mutableStateOf(if (canPostPublic) "default" else "contacts") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Text Status") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(android.graphics.Color.parseColor(selectedColor)))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { if (it.length <= 500) text = it },
                        placeholder = {
                            Text(
                                text = "Type a status...",
                                color = Color.White.copy(alpha = 0.7f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        },
                        textStyle = MaterialTheme.typography.titleMedium.copy(
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            fontFamily = when (selectedFont) {
                                "serif" -> FontFamily.Serif
                                "mono" -> FontFamily.Monospace
                                else -> FontFamily.SansSerif
                            },
                            fontWeight = if (selectedFont == "bold") FontWeight.Bold else FontWeight.Medium
                        ),
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    STATUS_BG_COLORS.forEach { hex ->
                        val c = Color(android.graphics.Color.parseColor(hex))
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (selectedColor == hex) 2.5.dp else 0.dp,
                                    color = if (selectedColor == hex) Color.White else Color.Transparent,
                                    shape = CircleShape
                                )
                                .clickable { selectedColor = hex }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FONT_OPTIONS.forEach { font ->
                        FilterChip(
                            selected = selectedFont == font,
                            onClick = { selectedFont = font },
                            label = { Text(font.replaceFirstChar { it.uppercase() }, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = ZappEmerald,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }

                if (canPostPublic) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = scope == "contacts",
                            onClick = { scope = "contacts" },
                            label = { Text("Contacts") }
                        )
                        FilterChip(
                            selected = scope != "contacts",
                            onClick = { scope = "default" },
                            label = { Text("Public") }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onPublish(text, selectedColor, selectedFont, scope) },
                enabled = text.isNotBlank() && !isPosting,
                colors = ButtonDefaults.buttonColors(containerColor = ZappEmerald)
            ) {
                Text(if (isPosting) "Posting..." else "Share (${expiryHours}h)")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isPosting) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun MediaCaptionDialog(
    isVideo: Boolean,
    isPosting: Boolean,
    canPostPublic: Boolean,
    onDismiss: () -> Unit,
    onPublish: (caption: String?, scope: String) -> Unit
) {
    var caption by remember { mutableStateOf("") }
    var scope by remember { mutableStateOf(if (canPostPublic) "default" else "contacts") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isVideo) "Share Video Status" else "Share Photo Status") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = caption,
                    onValueChange = { if (it.length <= 300) caption = it },
                    label = { Text("Caption (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (canPostPublic) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = scope == "contacts",
                            onClick = { scope = "contacts" },
                            label = { Text("Contacts") }
                        )
                        FilterChip(
                            selected = scope != "contacts",
                            onClick = { scope = "default" },
                            label = { Text("Public") }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onPublish(caption.ifBlank { null }, scope) },
                enabled = !isPosting,
                colors = ButtonDefaults.buttonColors(containerColor = ZappEmerald)
            ) {
                Text(if (isPosting) "Uploading..." else "Post")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isPosting) {
                Text("Cancel")
            }
        }
    )
}

private fun formatShortTime(iso: String): String {
    return runCatching {
        Instant.parse(iso)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("hh:mm a", Locale.US))
    }.getOrDefault("")
}
