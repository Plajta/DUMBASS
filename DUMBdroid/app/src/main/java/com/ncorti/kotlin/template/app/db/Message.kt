package com.ncorti.kotlin.template.app.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "messages")
data class Message(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val content: ByteArray,
    val senderId: String,        // UUID — stable identity
    val senderName: String = "", // Display nickname
    val timestamp: Long = System.currentTimeMillis(),
    val urgency: Int = 0,
    val ttl: Int = 30
) {
    val isUrgent: Boolean get() = urgency >= 10

    /** Show nickname if available, otherwise senderId */
    val displayName: String get() = senderName.ifEmpty { senderId.take(8) }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as Message
        if (id != other.id) return false
        if (!content.contentEquals(other.content)) return false
        if (senderId != other.senderId) return false
        if (senderName != other.senderName) return false
        if (timestamp != other.timestamp) return false
        if (urgency != other.urgency) return false
        return true
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + content.contentHashCode()
        result = 31 * result + senderId.hashCode()
        result = 31 * result + senderName.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + urgency
        return result
    }
}
