package com.ncorti.kotlin.template.app

import android.app.Activity
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ncorti.kotlin.template.app.db.MessageRepository
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import androidx.lifecycle.lifecycleScope

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        findViewById<android.view.View>(R.id.btn_back).setOnClickListener {
            finish()
        }

        // Nickname
        val prefs = getSharedPreferences("mesh_prefs", MODE_PRIVATE)
        val currentNick = prefs.getString("nickname", android.os.Build.MODEL) ?: "Unknown"
        val textNick = findViewById<TextView>(R.id.text_current_nickname)
        textNick.text = currentNick

        findViewById<LinearLayout>(R.id.option_nickname).setOnClickListener {
            showNicknameDialog(prefs, textNick)
        }

        // Logs
        findViewById<LinearLayout>(R.id.option_logs).setOnClickListener {
            startActivity(android.content.Intent(this, LogActivity::class.java))
        }

        // Ping User
        val textPingStatus = findViewById<TextView>(R.id.text_ping_status)
        findViewById<LinearLayout>(R.id.option_ping).setOnClickListener {
            showPingDialog(prefs, textPingStatus)
        }

        // Force Sync
        findViewById<LinearLayout>(R.id.option_force_sync).setOnClickListener {
            (application as MeshApp).bleManager.forceSync()
            Toast.makeText(this, "Syncing...", Toast.LENGTH_SHORT).show()
        }

        // Clear Messages
        findViewById<LinearLayout>(R.id.option_clear).setOnClickListener {
            showClearDialog()
        }

        // Build Time
        val buildTime = try {
            BuildConfig.BUILD_TIME
        } catch (e: Exception) {
            "Unknown"
        }
        findViewById<TextView>(R.id.text_build_time).text = "Built: $buildTime\nv${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

        // Observe RSSI
        val app = application as MeshApp
        lifecycleScope.launch {
            app.bleManager.lastRssi.collect { rssi ->
                val lastTarget = prefs.getString("last_ping_target", "None")
                textPingStatus.text = "Target: $lastTarget  Signal: ${rssi ?: "?"} dBm"
            }
        }
        
        // Auto-refresh signal strength every second
        lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(1000)
                if (prefs.getString("last_ping_target", "")?.isNotEmpty() == true) {
                    app.bleManager.requestSignalStrengthUpdate()
                }
            }
        }
    }

    private fun showNicknameDialog(prefs: android.content.SharedPreferences, textView: TextView) {
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.layout_dialog_nickname)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))

        val current = prefs.getString("nickname", "") ?: ""
        val editNick = dialog.findViewById<EditText>(R.id.edit_nickname)
        editNick.setText(current)
        editNick.setSelection(editNick.text.length)

        dialog.findViewById<android.view.View>(R.id.btn_cancel).setOnClickListener {
            dialog.dismiss()
        }

        dialog.findViewById<android.view.View>(R.id.btn_save).setOnClickListener {
            val newName = editNick.text.toString().trim()
            if (newName.isNotEmpty()) {
                prefs.edit().putString("nickname", newName).apply()
                (application as MeshApp).bleManager.currentNickname = newName
                textView.text = newName
                Toast.makeText(this, "Nickname saved", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        
        dialog.show()
    }

    private fun showClearDialog() {
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.layout_dialog_clear)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))

        dialog.findViewById<android.view.View>(R.id.btn_cancel).setOnClickListener {
            dialog.dismiss()
        }

        dialog.findViewById<android.view.View>(R.id.btn_delete_all).setOnClickListener {
             lifecycleScope.launch {
                (application as MeshApp).repository.deleteAll()
            }
            Toast.makeText(this, "Messages cleared", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
        
        dialog.show()
    }

    private fun showPingDialog(prefs: android.content.SharedPreferences, textStatus: TextView) {
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.layout_dialog_ping)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))

        val editTarget = dialog.findViewById<EditText>(R.id.edit_target_user)

        dialog.findViewById<android.view.View>(R.id.btn_cancel).setOnClickListener {
            dialog.dismiss()
        }

        dialog.findViewById<android.view.View>(R.id.btn_ping).setOnClickListener {
            val target = editTarget.text.toString().trim()
            if (target.isNotEmpty()) {
                prefs.edit().putString("last_ping_target", target).apply()
                textStatus.text = "Target: $target  Signal: Checking..."
                
                val myId = prefs.getString("user_id", java.util.UUID.randomUUID().toString()) ?: ""
                val myNick = prefs.getString("nickname", android.os.Build.MODEL) ?: "Unknown"
                
                (application as MeshApp).bleManager.createAndBroadcastNewMessage(
                    content = "PING @$target".toByteArray(),
                    senderId = myId,
                    senderName = myNick,
                    urgency = 15 // High Urgency
                )
                (application as MeshApp).bleManager.requestSignalStrengthUpdate()
                Toast.makeText(this, "Ping sent & Signal checked", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        
        dialog.show()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
             getSharedPreferences("mesh_prefs", MODE_PRIVATE).edit().remove("last_ping_target").apply()
        }
    }
}
