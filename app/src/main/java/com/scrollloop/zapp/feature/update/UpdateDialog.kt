package com.scrollloop.zapp.feature.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.scrollloop.zapp.core.theme.ZappEmerald
import java.io.File
import java.util.Locale

@Composable
fun UpdateDialog(
    updateStatus: UpdateStatus,
    downloadState: DownloadState,
    canInstallPackages: Boolean,
    onDownloadClick: (String) -> Unit,
    onInstallClick: (File) -> Unit,
    onOpenInstallPermissionSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val isForceUpdate = updateStatus is UpdateStatus.ForceUpdate
    val info = when (updateStatus) {
        is UpdateStatus.ForceUpdate -> updateStatus.info
        is UpdateStatus.OptionalUpdate -> updateStatus.info
        is UpdateStatus.UpToDate -> return
    }

    AlertDialog(
        onDismissRequest = {
            if (!isForceUpdate) onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = !isForceUpdate,
            dismissOnClickOutside = !isForceUpdate
        ),
        icon = {
            Icon(
                imageVector = Icons.Default.SystemUpdate,
                contentDescription = null,
                tint = ZappEmerald
            )
        },
        title = {
            Text(
                text = if (isForceUpdate) "Update Required" else "Update Available",
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (isForceUpdate) {
                        "A critical update (build ${info.latestVersion}) is required to continue using Zapp."
                    } else {
                        "Zapp build ${info.latestVersion} is ready to download."
                    },
                    style = MaterialTheme.typography.bodyMedium
                )

                if (info.releaseNotes.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "What's new",
                        style = MaterialTheme.typography.labelLarge,
                        color = ZappEmerald
                    )
                    Text(
                        text = info.releaseNotes,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                when (downloadState) {
                    is DownloadState.Downloading -> {
                        Spacer(modifier = Modifier.height(4.dp))
                        if (downloadState.progress in 0f..1f) {
                            LinearProgressIndicator(
                                progress = { downloadState.progress },
                                modifier = Modifier.fillMaxWidth(),
                                color = ZappEmerald
                            )
                            val pct = (downloadState.progress * 100).toInt()
                            Text(
                                text = "Downloading… $pct% (${formatBytes(downloadState.bytesDownloaded)} / ${formatBytes(downloadState.totalBytes)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = ZappEmerald
                            )
                            Text(
                                text = "Downloading… ${formatBytes(downloadState.bytesDownloaded)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    is DownloadState.Downloaded -> {
                        Text(
                            text = if (canInstallPackages) {
                                "Update downloaded and ready to install."
                            } else {
                                "Enable \"Install unknown apps\" for Zapp to install this update."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ZappEmerald
                        )
                    }

                    is DownloadState.Error -> {
                        Text(
                            text = downloadState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    DownloadState.Idle -> Unit
                }
            }
        },
        confirmButton = {
            when (downloadState) {
                is DownloadState.Idle, is DownloadState.Error -> {
                    Button(
                        onClick = { onDownloadClick(info.apkDownloadUrl) },
                        colors = ButtonDefaults.buttonColors(containerColor = ZappEmerald)
                    ) {
                        Text(if (downloadState is DownloadState.Error) "Retry Download" else "Download Update")
                    }
                }

                is DownloadState.Downloading -> {
                    Button(
                        onClick = {},
                        enabled = false,
                        colors = ButtonDefaults.buttonColors(containerColor = ZappEmerald)
                    ) {
                        Text("Downloading…")
                    }
                }

                is DownloadState.Downloaded -> {
                    if (canInstallPackages) {
                        Button(
                            onClick = { onInstallClick(downloadState.apkFile) },
                            colors = ButtonDefaults.buttonColors(containerColor = ZappEmerald)
                        ) {
                            Text("Install")
                        }
                    } else {
                        Button(
                            onClick = onOpenInstallPermissionSettings,
                            colors = ButtonDefaults.buttonColors(containerColor = ZappEmerald)
                        ) {
                            Text("Allow & Install")
                        }
                    }
                }
            }
        },
        dismissButton = {
            if (!isForceUpdate && downloadState !is DownloadState.Downloading) {
                TextButton(onClick = onDismiss) {
                    Text("Later")
                }
            }
        }
    )
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB", mb)
    } else {
        val kb = bytes / 1024.0
        String.format(Locale.US, "%.0f KB", kb)
    }
}
