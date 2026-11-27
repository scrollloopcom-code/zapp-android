package com.scrollloop.zapp.feature.chat

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.scrollloop.zapp.core.database.CachedMessageDao
import com.scrollloop.zapp.core.database.CachedMessageEntity
import com.scrollloop.zapp.core.model.Message
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.storage.storage
import io.ktor.http.ContentType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface OfflineMessageWorkerEntryPoint {
    fun supabaseClient(): SupabaseClient
    fun offlineQueueManager(): OfflineQueueManager
    fun cachedMessageDao(): CachedMessageDao
}

@Serializable
private data class QueuedMessageInsert(
    @SerialName("conversation_id") val conversationId: String,
    @SerialName("sender_id") val senderId: String,
    @SerialName("reply_to_id") val replyToId: String? = null,
    val kind: String,
    val content: String? = null,
    @SerialName("media_url") val mediaUrl: String? = null,
    @SerialName("media_storage_path") val mediaStoragePath: String? = null,
    @SerialName("file_name") val fileName: String? = null,
    @SerialName("file_size") val fileSize: Long? = null,
    val status: String = "sent"
)

class OfflineMessageWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            OfflineMessageWorkerEntryPoint::class.java
        )
        val supabase = entryPoint.supabaseClient()
        val queueManager = entryPoint.offlineQueueManager()
        val messageDao = entryPoint.cachedMessageDao()

        runCatching { supabase.auth.loadFromStorage() }
        if (supabase.auth.currentUserOrNull() == null) {
            return Result.retry()
        }

        val pending = queueManager.getAll()
        if (pending.isEmpty()) return Result.success()

        var anyRetryableFailure = false

        for (item in pending) {
            try {
                var uploadedUrl: String? = null
                var storagePath: String? = null

                if (!item.localFilePath.isNullOrBlank()) {
                    val file = File(item.localFilePath)
                    if (file.exists()) {
                        val bytes = file.readBytes()
                        val safeName = (item.fileName ?: file.name)
                            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                            .take(100)
                        val path = "${item.conversationId}/${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}-$safeName"
                        val bucket = supabase.storage.from("chat-media")
                        bucket.upload(path, bytes) {
                            item.mimeType?.let { mime ->
                                runCatching { contentType = ContentType.parse(mime) }
                            }
                            upsert = false
                        }
                        uploadedUrl = bucket.publicUrl(path)
                        storagePath = path
                    }
                }

                val inserted = supabase.from("messages")
                    .insert(
                        QueuedMessageInsert(
                            conversationId = item.conversationId,
                            senderId = item.senderId,
                            replyToId = item.replyToId,
                            kind = item.kind,
                            content = item.content,
                            mediaUrl = uploadedUrl,
                            mediaStoragePath = storagePath,
                            fileName = item.fileName,
                            fileSize = item.fileSize,
                            status = "sent"
                        )
                    ) {
                        select()
                    }
                    .decodeSingle<Message>()

                queueManager.remove(item.localId)
                item.localFilePath?.let { path ->
                    runCatching { File(path).delete() }
                }

                messageDao.upsertAll(
                    listOf(
                        CachedMessageEntity(
                            id = inserted.id,
                            conversationId = inserted.conversationId,
                            senderId = inserted.senderId,
                            kind = inserted.kind,
                            content = inserted.content,
                            mediaUrl = inserted.mediaUrl,
                            fileName = inserted.fileName,
                            status = inserted.status,
                            isDeletedEveryone = inserted.isDeletedEveryone,
                            createdAt = inserted.createdAt
                        )
                    )
                )
            } catch (_: Throwable) {
                anyRetryableFailure = true
            }
        }

        return if (anyRetryableFailure) Result.retry() else Result.success()
    }
}
