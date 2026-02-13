package com.ncorti.kotlin.template.app.db

import kotlinx.coroutines.flow.Flow
import java.util.concurrent.TimeUnit

class MessageRepository(private val messageDao: MessageDao) {

    val allMessages: Flow<List<Message>> = messageDao.getAllMessages()

    suspend fun insert(message: Message) {
        messageDao.insert(message)
    }

    suspend fun exists(id: String): Boolean {
        return messageDao.exists(id)
    }

    suspend fun cleanupOldMessages() {
        // Delete messages older than 30 minutes
        val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(30)
        messageDao.deleteOldMessages(cutoff)
    }

    suspend fun deleteAll() {
        messageDao.deleteAll()
    }

    /**
     * Get messages from the last 15 minutes only.
     * Used when syncing to a newly connected device — we don't flood them with stale data.
     */
    suspend fun getRecentMessages(): List<Message> {
        val cutoff = System.currentTimeMillis() - TimeUnit.MINUTES.toMillis(15)
        return messageDao.getRecentMessages(cutoff)
    }
}
