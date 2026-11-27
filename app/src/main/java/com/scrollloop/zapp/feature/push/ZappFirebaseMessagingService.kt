package com.scrollloop.zapp.feature.push

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.scrollloop.zapp.MainActivity
import com.scrollloop.zapp.ZappApplication
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ZappFirebaseMessagingService : FirebaseMessagingService() {

    @Inject
    lateinit var pushTokenManager: PushTokenManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        serviceScope.launch {
            pushTokenManager.syncTokenToProfile(token)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)

        val data = message.data
        val channelId = resolveChannelId(data)
        val title = data["title"]
            ?: message.notification?.title
            ?: defaultTitleForChannel(channelId)
        val body = data["body"]
            ?: message.notification?.body
            ?: ""

        if (title.isBlank() && body.isBlank()) return

        showNotification(
            channelId = channelId,
            title = title,
            body = body,
            data = data
        )
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun resolveChannelId(data: Map<String, String>): String {
        val explicit = data["channel_id"] ?: data["channel"]
        if (explicit == ZappApplication.CHANNEL_CALLS ||
            explicit == ZappApplication.CHANNEL_ANNOUNCEMENTS ||
            explicit == ZappApplication.CHANNEL_MESSAGES
        ) {
            return explicit
        }

        return when ((data["type"] ?: data["kind"])?.lowercase()) {
            "call", "calls", "incoming_call" -> ZappApplication.CHANNEL_CALLS
            "announcement", "announcements", "system" -> ZappApplication.CHANNEL_ANNOUNCEMENTS
            else -> ZappApplication.CHANNEL_MESSAGES
        }
    }

    private fun defaultTitleForChannel(channelId: String): String = when (channelId) {
        ZappApplication.CHANNEL_CALLS -> "Incoming Zapp Call"
        ZappApplication.CHANNEL_ANNOUNCEMENTS -> "Zapp Announcement"
        else -> "New Zapp Message"
    }

    private fun showNotification(
        channelId: String,
        title: String,
        body: String,
        data: Map<String, String>
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        val deepLinkUri = buildDeepLinkUri(data)
        val conversationId = data["conversation_id"] ?: data["conversationId"]
        val intent = Intent(this, MainActivity::class.java).apply {
            action = if (deepLinkUri != null) Intent.ACTION_VIEW else Intent.ACTION_MAIN
            this.data = deepLinkUri
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            conversationId?.takeIf { it.isNotBlank() }?.let { putExtra(EXTRA_CONVERSATION_ID, it) }
            data["call_id"]?.let { putExtra(EXTRA_CALL_ID, it) }
            (data["type"] ?: data["kind"])?.let { putExtra(EXTRA_PUSH_TYPE, it) }
        }

        val notificationId = (data["notification_id"] ?: conversationId ?: title).hashCode()
        val pendingIntent = PendingIntent.getActivity(
            this,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val priority = when (channelId) {
            ZappApplication.CHANNEL_ANNOUNCEMENTS -> NotificationCompat.PRIORITY_DEFAULT
            else -> NotificationCompat.PRIORITY_HIGH
        }

        val category = when (channelId) {
            ZappApplication.CHANNEL_CALLS -> NotificationCompat.CATEGORY_CALL
            ZappApplication.CHANNEL_ANNOUNCEMENTS -> NotificationCompat.CATEGORY_STATUS
            else -> NotificationCompat.CATEGORY_MESSAGE
        }

        val smallIcon = when {
            applicationInfo.icon != 0 -> applicationInfo.icon
            channelId == ZappApplication.CHANNEL_CALLS -> android.R.drawable.stat_sys_phone_call
            else -> android.R.drawable.stat_notify_chat
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(priority)
            .setCategory(category)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        NotificationManagerCompat.from(this).notify(notificationId, notification)
    }

    private fun buildDeepLinkUri(data: Map<String, String>): Uri? {
        val rawLink = data["deep_link"] ?: data["url"]
        if (!rawLink.isNullOrBlank()) {
            val normalized = if (rawLink.startsWith("/")) {
                "https://zapp.scrollloop.com$rawLink"
            } else {
                rawLink
            }
            return Uri.parse(normalized)
        }

        val conversationId = (data["conversation_id"] ?: data["conversationId"])?.takeIf { it.isNotBlank() }
        if (conversationId != null) {
            return Uri.parse("https://zapp.scrollloop.com/chat/$conversationId")
        }

        val inviteCode = data["invite_code"]?.takeIf { it.isNotBlank() }
        if (inviteCode != null) {
            return Uri.parse("https://zapp.scrollloop.com/invite/$inviteCode")
        }

        return null
    }

    companion object {
        const val EXTRA_CONVERSATION_ID = "extra_conversation_id"
        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_PUSH_TYPE = "extra_push_type"
    }
}
