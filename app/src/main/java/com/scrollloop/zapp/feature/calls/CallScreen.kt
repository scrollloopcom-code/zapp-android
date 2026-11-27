package com.scrollloop.zapp.feature.calls

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.scrollloop.zapp.core.model.Profile
import com.scrollloop.zapp.core.theme.ZappDarkSurface
import com.scrollloop.zapp.core.theme.ZappEmerald
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

@Composable
fun CallScreen(
    conversationId: String = "",
    kind: String = "voice",
    callee: Profile? = null,
    onNavigateBack: () -> Unit = {},
    viewModel: CallViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isMuted by viewModel.isMuted.collectAsStateWithLifecycle()
    val isCameraOff by viewModel.isCameraOff.collectAsStateWithLifecycle()
    val isSpeakerOn by viewModel.isSpeakerOn.collectAsStateWithLifecycle()
    val isFrontCamera by viewModel.isFrontCamera.collectAsStateWithLifecycle()
    val hasRemoteVideo by viewModel.hasRemoteVideo.collectAsStateWithLifecycle()

    val activeCall = uiState.activeCall
    var launchedCallForConv by remember(conversationId, kind) { mutableStateOf(false) }
    var hadActiveCall by remember { mutableStateOf(false) }

    val requiredPermissions = remember(kind) {
        if (kind == "video") {
            arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        } else {
            arrayOf(Manifest.permission.RECORD_AUDIO)
        }
    }

    val hasAllPermissions = requiredPermissions.all { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val audioGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (audioGranted && activeCall == null && conversationId.isNotBlank() && !launchedCallForConv) {
            launchedCallForConv = true
            viewModel.startCall(conversationId = conversationId, kind = kind, callee = callee)
        } else if (!audioGranted && activeCall == null) {
            onNavigateBack()
        }
    }

    LaunchedEffect(conversationId, kind, activeCall) {
        if (activeCall != null) {
            hadActiveCall = true
            return@LaunchedEffect
        }
        if (hadActiveCall) {
            onNavigateBack()
            return@LaunchedEffect
        }
        if (conversationId.isNotBlank() && !launchedCallForConv) {
            if (hasAllPermissions) {
                launchedCallForConv = true
                viewModel.startCall(conversationId = conversationId, kind = kind, callee = callee)
            } else {
                permissionLauncher.launch(requiredPermissions)
            }
        }
    }

    val call = activeCall ?: return
    val isVideo = call.kind == "video"
    val isIncomingRinging =
        call.direction == CallDirection.INCOMING && call.status == ActiveCallStatus.RINGING
    val isConnected = call.status == ActiveCallStatus.CONNECTED
    val showRemoteVideo = isVideo && isConnected && hasRemoteVideo
    val peerName = call.peer.displayName.ifBlank { call.peer.username }

    val statusText = when {
        call.error != null -> call.error
        isConnected -> formatDurationMmSs(call.durationSeconds)
        isIncomingRinging -> if (isVideo) "Incoming video call" else "Incoming voice call"
        call.status == ActiveCallStatus.RINGING -> "Ringing..."
        call.status == ActiveCallStatus.CONNECTING -> "Connecting..."
        else -> "Ended"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B141A))
    ) {
        if (showRemoteVideo) {
            WebRtcVideoView(
                modifier = Modifier.fillMaxSize(),
                eglBaseContext = viewModel.eglBaseContext,
                mirror = false,
                zOrderMediaOverlay = false,
                onAttach = { sink -> viewModel.webRtcManager.attachRemoteSink(sink) },
                onDetach = { sink -> viewModel.webRtcManager.detachRemoteSink(sink) }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color(0x2800A884),
                                Color(0xF5111B21),
                                Color(0xFF0B141A)
                            )
                        )
                    )
            )
        }

        // Top Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 24.dp, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                color = ZappDarkSurface.copy(alpha = 0.85f),
                shape = RoundedCornerShape(50),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.1f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = ZappEmerald,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (isVideo) "Zapp Video Call" else "Zapp Voice Call",
                        color = ZappEmerald,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = peerName,
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = statusText,
                color = when {
                    call.error != null -> Color(0xFFF15C6D)
                    isConnected -> Color(0xFF25D366)
                    else -> Color(0xFFAEBAC1)
                },
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }

        // Center pulsing avatar when no fullscreen remote video
        if (!showRemoteVideo) {
            Box(
                modifier = Modifier.align(Alignment.Center),
                contentAlignment = Alignment.Center
            ) {
                if (call.status == ActiveCallStatus.RINGING) {
                    PulsingAvatarHalo()
                }
                PeerAvatarCircle(
                    avatarUrl = call.peer.avatarUrl,
                    name = peerName,
                    sizeDp = 128
                )
            }
        }

        // Local video PiP
        if (isVideo && !isCameraOff && !isIncomingRinging) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 132.dp)
                    .size(width = 112.dp, height = 160.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(ZappDarkSurface)
                    .border(2.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(18.dp))
            ) {
                WebRtcVideoView(
                    modifier = Modifier.fillMaxSize(),
                    eglBaseContext = viewModel.eglBaseContext,
                    mirror = isFrontCamera,
                    zOrderMediaOverlay = true,
                    onAttach = { sink -> viewModel.webRtcManager.attachLocalSink(sink) },
                    onDetach = { sink -> viewModel.webRtcManager.detachLocalSink(sink) }
                )
            }
        }

        // Bottom Controls
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 28.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isIncomingRinging) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(56.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = { viewModel.declineCall() },
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEA0038))
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = "Decline",
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Decline", color = Color(0xFFAEBAC1), fontSize = 12.sp)
                    }

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = {
                                if (hasAllPermissions) {
                                    viewModel.acceptCall()
                                } else {
                                    permissionLauncher.launch(requiredPermissions)
                                }
                            },
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(ZappEmerald)
                        ) {
                            Icon(
                                imageVector = if (isVideo) Icons.Default.Videocam else Icons.Default.Call,
                                contentDescription = "Accept",
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("Accept", color = Color(0xFFAEBAC1), fontSize = 12.sp)
                    }
                }
            } else {
                Surface(
                    color = ZappDarkSurface.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(32.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.1f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CallControlButton(
                            icon = if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = if (isMuted) "Unmute" else "Mute",
                            active = isMuted,
                            onClick = { viewModel.toggleMute() }
                        )

                        if (isVideo) {
                            CallControlButton(
                                icon = if (isCameraOff) Icons.Default.VideocamOff else Icons.Default.Videocam,
                                contentDescription = if (isCameraOff) "Camera On" else "Camera Off",
                                active = isCameraOff,
                                onClick = { viewModel.toggleCamera() }
                            )

                            CallControlButton(
                                icon = Icons.Default.Cameraswitch,
                                contentDescription = "Switch Camera",
                                active = false,
                                onClick = { viewModel.switchCamera() }
                            )
                        }

                        CallControlButton(
                            icon = if (isSpeakerOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.Hearing,
                            contentDescription = if (isSpeakerOn) "Speaker On (tap for Earpiece)" else "Earpiece (tap for Speaker)",
                            active = isSpeakerOn,
                            onClick = { viewModel.toggleSpeaker() }
                        )

                        IconButton(
                            onClick = { viewModel.endCall() },
                            modifier = Modifier
                                .size(width = 56.dp, height = 48.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color(0xFFEA0038))
                        ) {
                            Icon(
                                imageVector = Icons.Default.CallEnd,
                                contentDescription = "End Call",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallControlButton(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else Color(0xFF2A3942))
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) Color(0xFF111B21) else Color.White,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun PulsingAvatarHalo() {
    val transition = rememberInfiniteTransition(label = "ringHalo")
    val scale by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.38f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Restart
        ),
        label = "haloScale"
    )
    Box(
        modifier = Modifier
            .size(136.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(ZappEmerald.copy(alpha = 0.22f))
    )
}

@Composable
private fun PeerAvatarCircle(
    avatarUrl: String?,
    name: String,
    sizeDp: Int
) {
    Box(
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .background(ZappDarkSurface)
            .border(2.dp, ZappEmerald.copy(alpha = 0.6f), CircleShape),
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
                color = Color.White,
                fontSize = (sizeDp / 3).sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun WebRtcVideoView(
    modifier: Modifier,
    eglBaseContext: org.webrtc.EglBase.Context,
    mirror: Boolean,
    zOrderMediaOverlay: Boolean,
    onAttach: (org.webrtc.VideoSink) -> Unit,
    onDetach: (org.webrtc.VideoSink) -> Unit
) {
    var rendererRef by remember { mutableStateOf<SurfaceViewRenderer?>(null) }

    LaunchedEffect(rendererRef, mirror) {
        rendererRef?.setMirror(mirror)
    }

    DisposableEffect(Unit) {
        onDispose {
            rendererRef?.let { renderer ->
                onDetach(renderer)
                runCatching { renderer.release() }
            }
            rendererRef = null
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
                setEnableHardwareScaler(true)
                setMirror(mirror)
                setZOrderMediaOverlay(zOrderMediaOverlay)
                onAttach(this)
                rendererRef = this
            }
        }
    )
}

private fun formatDurationMmSs(totalSeconds: Int): String {
    val hrs = totalSeconds / 3600
    val mins = (totalSeconds % 3600) / 60
    val secs = totalSeconds % 60
    return if (hrs > 0) {
        "%02d:%02d:%02d".format(hrs, mins, secs)
    } else {
        "%02d:%02d".format(mins, secs)
    }
}
