package com.scrollloop.zapp.feature.calls

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.scrollloop.zapp.core.model.Profile
import com.scrollloop.zapp.core.theme.ZappEmerald
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun CallsScreen(
    onStartCall: (conversationId: String, peer: Profile, kind: String) -> Unit = { _, _, _ -> },
    onOpenConversation: (conversationId: String) -> Unit = {},
    viewModel: CallViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshCallLogs()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        if (uiState.isLoadingLogs && uiState.callLogs.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = ZappEmerald)
            }
            return@Column
        }

        if (uiState.callLogs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Call,
                            contentDescription = null,
                            tint = ZappEmerald,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "No recent calls",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Your voice and video calls will appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    IconButton(onClick = { viewModel.refreshCallLogs() }) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh calls",
                            tint = ZappEmerald
                        )
                    }
                }
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 4.dp)
        ) {
            items(
                items = uiState.callLogs,
                key = { it.log.id }
            ) { item ->
                CallLogRowItem(
                    item = item,
                    currentUserId = uiState.currentUserId.orEmpty(),
                    onOpenConversation = onOpenConversation,
                    onStartCall = onStartCall
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
                )
            }
        }
    }
}

@Composable
private fun CallLogRowItem(
    item: CallLogWithUsers,
    currentUserId: String,
    onOpenConversation: (String) -> Unit,
    onStartCall: (String, Profile, String) -> Unit
) {
    val log = item.log
    val isOutgoing = log.callerId == currentUserId
    val otherUser = if (isOutgoing) item.callee else item.caller
    val displayName = otherUser?.displayName?.ifBlank { otherUser.username }
        ?: otherUser?.username
        ?: "Zapp User"
    val isMissed = !isOutgoing && (log.status == "missed" || log.status == "declined")
    val isFailedOutgoing = isOutgoing && (log.status == "missed" || log.status == "declined")
    val dangerColor = Color(0xFFEA0038)

    val statusText = when (log.status) {
        "missed" -> "Missed"
        "declined" -> "Declined"
        "ringing" -> "Ringing"
        else -> if (log.durationSeconds > 0) formatShortDuration(log.durationSeconds) else "Ended"
    }
    val timeText = formatCallTimestamp(log.startedAt)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenConversation(log.conversationId) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CallPeerAvatar(avatarUrl = otherUser?.avatarUrl, name = displayName)

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = displayName,
                    color = if (isMissed) dangerColor else MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (otherUser?.isVerified == true) {
                    Icon(
                        imageVector = Icons.Default.Verified,
                        contentDescription = "Verified",
                        tint = Color(0xFF1D9BF0),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val arrowIcon = when {
                    isMissed -> Icons.AutoMirrored.Filled.CallMissed
                    isOutgoing -> Icons.AutoMirrored.Filled.CallMade
                    else -> Icons.AutoMirrored.Filled.CallReceived
                }
                val arrowTint = if (isMissed || isFailedOutgoing) dangerColor else ZappEmerald
                Icon(
                    imageVector = arrowIcon,
                    contentDescription = null,
                    tint = arrowTint,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "$timeText • $statusText",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (otherUser != null && !otherUser.isSystemAccount) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onStartCall(log.conversationId, otherUser, "voice") }) {
                    Icon(
                        imageVector = Icons.Default.Call,
                        contentDescription = "Voice call $displayName",
                        tint = ZappEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = { onStartCall(log.conversationId, otherUser, "video") }) {
                    Icon(
                        imageVector = Icons.Default.Videocam,
                        contentDescription = "Video call $displayName",
                        tint = ZappEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CallPeerAvatar(avatarUrl: String?, name: String) {
    Box(
        modifier = Modifier
            .size(46.dp)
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
            val initials = name.trim()
                .split(" ")
                .filter { it.isNotBlank() }
                .take(2)
                .joinToString("") { it.first().uppercaseChar().toString() }
                .ifBlank { "Z" }
            Text(
                text = initials,
                color = ZappEmerald,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp
            )
        }
    }
}

private fun formatShortDuration(seconds: Int): String {
    val mins = seconds / 60
    val secs = seconds % 60
    return "%d:%02d".format(mins, secs)
}

private fun formatCallTimestamp(iso: String): String {
    return runCatching {
        val instant = Instant.parse(iso)
        val zone = ZoneId.systemDefault()
        val zdt = instant.atZone(zone)
        val today = LocalDate.now(zone)
        val date = zdt.toLocalDate()
        val timeFmt = DateTimeFormatter.ofPattern("hh:mm a", Locale.US)
        val timeStr = zdt.format(timeFmt)
        when (date) {
            today -> "Today, $timeStr"
            today.minusDays(1) -> "Yesterday, $timeStr"
            else -> "${zdt.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))}, $timeStr"
        }
    }.getOrDefault("")
}
