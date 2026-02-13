package com.ncorti.kotlin.template.app

import android.app.Application
import com.ncorti.kotlin.template.app.ble.BleMeshManager
import com.ncorti.kotlin.template.app.db.AppDatabase
import com.ncorti.kotlin.template.app.db.MessageRepository

class MeshApp : Application() {

    val database by lazy { AppDatabase.getDatabase(this) }
    val repository by lazy { MessageRepository(database.messageDao()) }
    val bleManager by lazy { BleMeshManager(this, repository) }

    override fun onCreate() {
        super.onCreate()
    }
}
