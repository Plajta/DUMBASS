package com.ncorti.kotlin.template.app.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    // All messages: urgent (pinned) first, then by timestamp
    @Query("SELECT * FROM messages ORDER BY timestamp ASC")
    fun getAllMessages(): Flow<List<Message>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(message: Message)

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE id = :id)")
    suspend fun exists(id: String): Boolean

    @Query("DELETE FROM messages WHERE timestamp < :cutoffTime")
    suspend fun deleteOldMessages(cutoffTime: Long)

    @Query("DELETE FROM messages")
    suspend fun deleteAll()

    // Get messages newer than a cutoff time (for syncing to new devices)
    @Query("SELECT * FROM messages WHERE timestamp >= :sinceTime ORDER BY timestamp ASC")
    suspend fun getRecentMessages(sinceTime: Long): List<Message>
}
