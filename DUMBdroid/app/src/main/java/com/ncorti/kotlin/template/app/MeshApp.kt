package com.ncorti.kotlin.template.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.ncorti.kotlin.template.app.ble.BleMeshManager
import com.ncorti.kotlin.template.app.db.AppDatabase
import com.ncorti.kotlin.template.app.db.MessageRepository

class MeshApp : Application() {

    val database by lazy { AppDatabase.getDatabase(this) }
    val repository by lazy { MessageRepository(database.messageDao()) }
    val bleManager by lazy { BleMeshManager(this, repository) }

    companion object {
        const val CHANNEL_ID = "urgent_messages"
        var isInForeground = false
            private set
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        // Track app foreground/background state
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                isInForeground = true
            }
            override fun onStop(owner: LifecycleOwner) {
                isInForeground = false
            }
        })
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Urgent Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for urgent mesh messages"
                enableVibration(true)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }
}
