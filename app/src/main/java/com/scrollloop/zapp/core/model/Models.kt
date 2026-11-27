package com.scrollloop.zapp.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class Profile(
    val id: String,
    val username: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    val about: String = "",
    @SerialName("is_online") val isOnline: Boolean = false,
    @SerialName("last_seen") val lastSeen: String = "",
    @SerialName("show_last_seen") val showLastSeen: Boolean = true,
    @SerialName("show_online") val showOnline: Boolean = true,
    @SerialName("read_receipts_enabled") val readReceiptsEnabled: Boolean = true,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("is_banned") val isBanned: Boolean = false,
    @SerialName("banned_at") val bannedAt: String? = null,
    @SerialName("banned_by") val bannedBy: String? = null,
    @SerialName("ban_reason") val banReason: String? = null,
    @SerialName("is_verified") val isVerified: Boolean = false,
    @SerialName("is_system_account") val isSystemAccount: Boolean = false,
    @SerialName("rate_limited_until") val rateLimitedUntil: String? = null,
    @SerialName("last_ip") val lastIp: String? = null,
    @SerialName("last_device") val lastDevice: String? = null,
    @SerialName("last_login_at") val lastLoginAt: String? = null,
    @SerialName("can_post_public_status") val canPostPublicStatus: Boolean = false,
    @SerialName("whatsapp_number") val whatsappNumber: String? = null,
    @SerialName("contact_email") val contactEmail: String? = null
)

@Serializable
data class Conversation(
    val id: String,
    val type: String,
    val name: String? = null,
    val description: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("disappearing_duration") val disappearingDuration: String? = null,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = ""
)

@Serializable
data class ConversationParticipant(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("user_id") val userId: String,
    val role: String = "member",
    @SerialName("is_pinned") val isPinned: Boolean = false,
    @SerialName("is_archived") val isArchived: Boolean = false,
    @SerialName("unread_count") val unreadCount: Int = 0,
    @SerialName("muted_until") val mutedUntil: String? = null,
    @SerialName("joined_at") val joinedAt: String = ""
)

@Serializable
data class LinkPreviewData(
    val url: String,
    val title: String? = null,
    val description: String? = null,
    val image: String? = null,
    val siteName: String? = null
)

@Serializable
data class Message(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String? = null,
    @SerialName("reply_to_id") val replyToId: String? = null,
    @SerialName("forwarded_from_id") val forwardedFromId: String? = null,
    val kind: String = "text",
    val content: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_thumbnail_url") val mediaThumbnailUrl: String? = null,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
    val status: String = "sent",
    @SerialName("delivered_at") val deliveredAt: String? = null,
    @SerialName("read_at") val readAt: String? = null,
    @SerialName("is_deleted_everyone") val isDeletedEveryone: Boolean = false,
    @SerialName("is_starred") val isStarred: Boolean = false,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("edited_at") val editedAt: String? = null,
    @SerialName("is_view_once") val isViewOnce: Boolean = false,
    @SerialName("viewed_at") val viewedAt: String? = null,
    @SerialName("media_storage_path") val mediaStoragePath: String? = null,
    @SerialName("media_expires_at") val mediaExpiresAt: String? = null,
    @SerialName("media_expired") val mediaExpired: Boolean = false,
    @SerialName("link_preview") val linkPreview: LinkPreviewData? = null,
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class CallLog(
    val id: String,
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("caller_id") val callerId: String,
    @SerialName("callee_id") val calleeId: String,
    val kind: String,
    val status: String,
    @SerialName("duration_seconds") val durationSeconds: Int = 0,
    @SerialName("call_id") val callId: String? = null,
    @SerialName("offer_sdp") val offerSdp: JsonObject? = null,
    @SerialName("started_at") val startedAt: String = "",
    @SerialName("ended_at") val endedAt: String? = null
)

@Serializable
data class StatusRow(
    val id: String,
    @SerialName("user_id") val userId: String,
    val kind: String,
    val content: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_storage_path") val mediaStoragePath: String? = null,
    @SerialName("background_color") val backgroundColor: String? = null,
    @SerialName("font_style") val fontStyle: String? = null,
    @SerialName("visibility_scope") val visibilityScope: String = "default",
    @SerialName("view_count") val viewCount: Int = 0,
    @SerialName("expires_at") val expiresAt: String = "",
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class StatusViewRow(
    @SerialName("status_id") val statusId: String,
    @SerialName("viewer_id") val viewerId: String,
    @SerialName("viewed_at") val viewedAt: String = ""
)

@Serializable
data class SystemConfig(
    val key: String,
    val value: String,
    val description: String? = null,
    @SerialName("updated_by") val updatedBy: String? = null,
    @SerialName("updated_at") val updatedAt: String = ""
)

@Serializable
data class Announcement(
    val id: String,
    val title: String,
    val body: String,
    @SerialName("deliver_chat") val deliverChat: Boolean = false,
    @SerialName("deliver_banner") val deliverBanner: Boolean = false,
    @SerialName("banner_expires_at") val bannerExpiresAt: String? = null,
    @SerialName("is_active") val isActive: Boolean = true,
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class PollOption(
    val id: String,
    val text: String
)

@Serializable
data class Poll(
    val id: String,
    @SerialName("message_id") val messageId: String,
    val question: String,
    val options: List<PollOption> = emptyList(),
    @SerialName("allow_multiple") val allowMultiple: Boolean = false,
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class PollVote(
    @SerialName("poll_id") val pollId: String,
    @SerialName("user_id") val userId: String,
    @SerialName("option_id") val optionId: String,
    @SerialName("created_at") val createdAt: String = ""
)

@Serializable
data class MessageReaction(
    @SerialName("message_id") val messageId: String,
    @SerialName("user_id") val userId: String,
    val reaction: String,
    @SerialName("created_at") val createdAt: String = ""
)
