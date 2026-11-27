package com.scrollloop.zapp.feature.chat

import com.scrollloop.zapp.core.model.Conversation
import com.scrollloop.zapp.core.model.ConversationParticipant
import com.scrollloop.zapp.core.model.Message
import com.scrollloop.zapp.core.model.MessageReaction
import com.scrollloop.zapp.core.model.Profile
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class HomeNavTab {
    CHATS,
    STATUS,
    CALLS
}

enum class ChatFilterTab(val label: String) {
    ALL("All"),
    UNREAD("Unread"),
    GROUPS("Groups"),
    CHANNELS("Channels")
}

data class ConversationItem(
    val conversation: Conversation,
    val currentParticipant: ConversationParticipant,
    val otherUser: Profile? = null,
    val participants: List<Profile> = emptyList(),
    val lastMessage: Message? = null,
    val title: String,
    val avatarUrl: String?,
    val lastMessagePreview: String?,
    val lastMessageAt: String?,
    val unreadCount: Int,
    val isPinned: Boolean,
    val isArchived: Boolean,
    val isMuted: Boolean
) {
    val id: String get() = conversation.id
    val type: String get() = conversation.type
    val isVerified: Boolean get() = otherUser?.isVerified == true
}

data class ChatMessageItem(
    val message: Message,
    val sender: Profile? = null,
    val replyTo: Message? = null,
    val replyToSenderName: String? = null,
    val reactions: List<MessageReaction> = emptyList(),
    val isStarredByMe: Boolean = false,
    val isMine: Boolean = false
) {
    val id: String get() = message.id
}

@Serializable
data class PendingOutgoingMessage(
    val localId: String,
    val conversationId: String,
    val senderId: String,
    val kind: String,
    val content: String? = null,
    val replyToId: String? = null,
    val localFilePath: String? = null,
    val fileName: String? = null,
    val fileSize: Long? = null,
    val mimeType: String? = null,
    val createdAt: String
)

object ChatFormatters {
    val reactionEmojis: List<String> = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

    private val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
    private val dateFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())

    fun formatShortTime(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return runCatching {
            val instant = Instant.parse(iso)
            val zoned = instant.atZone(ZoneId.systemDefault())
            timeFormatter.format(zoned)
        }.getOrDefault("")
    }

    fun formatListTimestamp(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return runCatching {
            val instant = Instant.parse(iso)
            val zone = ZoneId.systemDefault()
            val targetDate = instant.atZone(zone).toLocalDate()
            val today = Instant.now().atZone(zone).toLocalDate()
            when {
                targetDate == today -> timeFormatter.format(instant.atZone(zone))
                targetDate == today.minusDays(1) -> "Yesterday"
                else -> dateFormatter.format(instant.atZone(zone))
            }
        }.getOrDefault("")
    }

    fun formatMessagePreview(message: Message?): String {
        if (message == null) return ""
        if (message.isDeletedEveryone) return "This message was deleted"
        return when (message.kind) {
            "image" -> message.content?.takeIf { it.isNotBlank() }?.let { "Photo: $it" } ?: "Photo"
            "video" -> message.content?.takeIf { it.isNotBlank() }?.let { "Video: $it" } ?: "Video"
            "audio" -> "Voice message"
            "document" -> message.fileName?.takeIf { it.isNotBlank() } ?: "Document"
            "sticker" -> "Sticker"
            "poll" -> message.content?.takeIf { it.isNotBlank() }?.let { "Poll: $it" } ?: "Poll"
            "call" -> "Call"
            else -> message.content.orEmpty()
        }
    }

    fun formatFileSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return ""
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
            else -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
