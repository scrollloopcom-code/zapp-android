package com.scrollloop.zapp.feature.chat

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.scrollloop.zapp.core.database.CachedMessageDao
import com.scrollloop.zapp.core.database.CachedMessageEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineQueueManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageDao: CachedMessageDao
) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val queueFile: File
        get() = File(context.filesDir, "pending_messages_queue.json")

    suspend fun enqueue(item: PendingOutgoingMessage) {
        mutex.withLock {
            val current = readAllLocked().toMutableList()
            current.removeAll { it.localId == item.localId }
            current.add(item)
            writeAllLocked(current)
        }

        messageDao.upsertAll(
            listOf(
                CachedMessageEntity(
                    id = item.localId,
                    conversationId = item.conversationId,
                    senderId = item.senderId,
                    kind = item.kind,
                    content = item.content,
                    mediaUrl = item.localFilePath,
                    fileName = item.fileName,
                    status = "pending",
                    isDeletedEveryone = false,
                    createdAt = item.createdAt
                )
            )
        )

        scheduleFlush()
    }

    suspend fun getAll(): List<PendingOutgoingMessage> = mutex.withLock {
        readAllLocked()
    }

    suspend fun remove(localId: String) {
        mutex.withLock {
            val current = readAllLocked().filterNot { it.localId == localId }
            writeAllLocked(current)
        }
    }

    fun scheduleFlush() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<OfflineMessageWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    private fun readAllLocked(): List<PendingOutgoingMessage> {
        if (!queueFile.exists()) return emptyList()
        return runCatching {
            val text = queueFile.readText()
            if (text.isBlank()) emptyList()
            else json.decodeFromString<List<PendingOutgoingMessage>>(text)
        }.getOrDefault(emptyList())
    }

    private fun writeAllLocked(items: List<PendingOutgoingMessage>) {
        runCatching {
            if (items.isEmpty()) {
                if (queueFile.exists()) queueFile.delete()
            } else {
                queueFile.writeText(json.encodeToString(items))
            }
        }
    }

    companion object {
        private const val WORK_NAME = "zapp_offline_message_flush"
    }
}
