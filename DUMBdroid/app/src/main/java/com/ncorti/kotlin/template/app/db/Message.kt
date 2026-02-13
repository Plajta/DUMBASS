package com.ncorti.kotlin.template.app.db

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "messages")
data class Message(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val content: ByteArray,
    val senderId: String,
    val timestamp: Long = System.currentTimeMillis(),
    val urgency: Int = 0, // 0 = normal, 1-9 = elevated, 10+ = URGENT (red + pinned)
    val ttl: Int = 30
) {
    val isUrgent: Boolean get() = urgency >= 10

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as Message

        if (id != other.id) return false
        if (!content.contentEquals(other.content)) return false
        if (senderId != other.senderId) return false
        if (timestamp != other.timestamp) return false
        if (urgency != other.urgency) return false

        return true
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + content.contentHashCode()
        result = 31 * result + senderId.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + urgency
        return result
    }
}
