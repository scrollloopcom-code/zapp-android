package com.scrollloop.zapp.core.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import javax.inject.Singleton

@Entity(tableName = "cached_conversations")
data class CachedConversationEntity(
    @PrimaryKey val id: String,
    val type: String,
    val title: String,
    val avatarUrl: String?,
    val lastMessagePreview: String?,
    val lastMessageAt: String?,
    val unreadCount: Int,
    val isPinned: Boolean,
    val isArchived: Boolean,
    val updatedAt: String
)

@Entity(tableName = "cached_messages")
data class CachedMessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val senderId: String?,
    val kind: String,
    val content: String?,
    val mediaUrl: String?,
    val fileName: String?,
    val status: String,
    val isDeletedEveryone: Boolean,
    val createdAt: String
)

@Dao
interface CachedConversationDao {
    @Query("SELECT * FROM cached_conversations ORDER BY isPinned DESC, updatedAt DESC")
    fun observeConversations(): Flow<List<CachedConversationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedConversationEntity>)

    @Query("DELETE FROM cached_conversations")
    suspend fun clearAll()
}

@Dao
interface CachedMessageDao {
    @Query("SELECT * FROM cached_messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun observeMessages(conversationId: String): Flow<List<CachedMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<CachedMessageEntity>)

    @Query("DELETE FROM cached_messages WHERE conversationId = :conversationId")
    suspend fun clearForConversation(conversationId: String)
}

@Database(
    entities = [CachedConversationEntity::class, CachedMessageEntity::class],
    version = 1,
    exportSchema = false
)
abstract class ZappDatabase : RoomDatabase() {
    abstract fun conversationDao(): CachedConversationDao
    abstract fun messageDao(): CachedMessageDao
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideZappDatabase(@ApplicationContext context: Context): ZappDatabase {
        return Room.databaseBuilder(
            context,
            ZappDatabase::class.java,
            "zapp_cache.db"
        ).fallbackToDestructiveMigration().build()
    }

    @Provides
    fun provideConversationDao(db: ZappDatabase): CachedConversationDao = db.conversationDao()

    @Provides
    fun provideMessageDao(db: ZappDatabase): CachedMessageDao = db.messageDao()
}
