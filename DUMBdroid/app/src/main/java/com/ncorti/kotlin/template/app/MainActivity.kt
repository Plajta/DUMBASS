package com.ncorti.kotlin.template.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ncorti.kotlin.template.app.ble.BleMeshManager
import com.ncorti.kotlin.template.app.databinding.ActivityMainBinding
import com.ncorti.kotlin.template.app.util.PermissionsHelper
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var bleManager: BleMeshManager
    private var urgentMode = false
    private lateinit var myNickname: String

    companion object {
        private const val MENU_LOGS = 1
        private const val MENU_NICKNAME = 2
        private const val MENU_CLEAR = 3
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val allGranted = permissions.entries.all { it.value }
            if (allGranted) {
                startMesh()
            } else {
                Toast.makeText(this, "Permissions required for Mesh", Toast.LENGTH_SHORT).show()
            }
        }


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Handle keyboard / system bars insets properly
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.rootLayout) { view, insets ->
            val imeInsets = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            val systemBars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            val bottomPadding = maxOf(imeInsets.bottom, systemBars.bottom)
            view.setPadding(
                view.paddingLeft,
                systemBars.top,
                view.paddingRight,
                bottomPadding
            )
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }

        val app = application as MeshApp
        bleManager = app.bleManager

        // Setup ⋮ menu button
        binding.btnMenu.setOnClickListener { anchor ->
            val popup = android.widget.PopupMenu(this, anchor)
            popup.menu.add(0, MENU_NICKNAME, 0, "✏️ Change Nickname")
            popup.menu.add(0, MENU_LOGS, 1, "📋 Show Logs")
            popup.menu.add(0, MENU_CLEAR, 2, "🗑️ Clear Messages")
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_NICKNAME -> { showNicknameDialog(); true }
                    MENU_LOGS -> { startActivity(android.content.Intent(this, LogActivity::class.java)); true }
                    MENU_CLEAR -> { showClearDialog(); true }
                    else -> false
                }
            }
            popup.show()
        }

        binding.editTextFactorial.hint = "Type a message..."

        // Load or generate nickname (default = device model name)
        val prefs = getSharedPreferences("mesh_prefs", MODE_PRIVATE)
        myNickname = prefs.getString("nickname", null) ?: Build.MODEL.also {
            prefs.edit().putString("nickname", it).apply()
        }
        // Keep a persistent unique ID for dedup (separate from display name)
        val myId = prefs.getString("user_id", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("user_id", it).apply()
        }
        
        // Setup RecyclerView
        val adapter = com.ncorti.kotlin.template.app.adapter.ChatAdapter(myId)
        binding.recyclerMessages.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.recyclerMessages.adapter = adapter

        // Setup Send Button — tap = normal, long-press = toggle urgent mode
        binding.buttonAppcompose.text = "Send"
        binding.buttonAppcompose.setOnClickListener {
            val text = binding.editTextFactorial.text.toString()
            if (text.isNotEmpty()) {
                val urgency = if (urgentMode) 10 else 0
                bleManager.createAndBroadcastNewMessage(text.toByteArray(), myId, myNickname, urgency)
                binding.editTextFactorial.text.clear()
                if (urgentMode) {
                    urgentMode = false
                    updateUrgentUI()
                }
            }
        }

        // Long-press Send to toggle urgent mode
        binding.buttonAppcompose.setOnLongClickListener {
            urgentMode = !urgentMode
            updateUrgentUI()
            Toast.makeText(this, if (urgentMode) "🚨 URGENT mode ON" else "Normal mode", Toast.LENGTH_SHORT).show()
            true
        }
        
        // Update EditText background
        binding.editTextFactorial.background = ContextCompat.getDrawable(this, R.drawable.bg_bubble_other)
        binding.editTextFactorial.setTextColor(ContextCompat.getColor(this, R.color.textPrimary))

        // Observe Messages
        lifecycleScope.launch {
            app.repository.allMessages.collect { messages ->
                adapter.submitList(messages) {
                    if (messages.isNotEmpty()) {
                        binding.recyclerMessages.scrollToPosition(messages.size - 1)
                    }
                }
                updatePinnedMessages(messages, adapter)
            }
        }
        
        // Observe Connection Count
        lifecycleScope.launch {
            bleManager.connectionCount.collect { count ->
                binding.description.text = if (count > 0) "Online ($count peers)" else "Searching for peers..."
            }
        }

        // Auto-start mesh
        checkAndStart()
    }

    // ─── Nickname Dialog ───────────────────────────────────────
    private fun showNicknameDialog() {
        val input = EditText(this).apply {
            setText(myNickname)
            setSelection(text.length)
            hint = "Enter your nickname"
            setPadding(48, 32, 48, 32)
        }

        AlertDialog.Builder(this)
            .setTitle("Change Nickname")
            .setMessage("Your name visible to other mesh peers:")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    myNickname = newName
                    getSharedPreferences("mesh_prefs", MODE_PRIVATE)
                        .edit().putString("nickname", newName).apply()
                    binding.title.text = "BLE Mesh · $newName"
                    Toast.makeText(this, "Nickname: $newName", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ─── Clear Messages Dialog ─────────────────────────────────
    private fun showClearDialog() {
        AlertDialog.Builder(this)
            .setTitle("Clear Messages")
            .setMessage("Delete all messages from this device?")
            .setPositiveButton("Clear") { _, _ ->
                lifecycleScope.launch {
                    (application as MeshApp).repository.deleteAll()
                    Toast.makeText(this@MainActivity, "Messages cleared", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ─── Pinned Urgent Messages ────────────────────────────────
    private fun updatePinnedMessages(
        messages: List<com.ncorti.kotlin.template.app.db.Message>,
        adapter: com.ncorti.kotlin.template.app.adapter.ChatAdapter
    ) {
        val urgentMessages = messages.filter { it.isUrgent }
        val container = binding.pinnedContainer
        val list = binding.pinnedMessagesList

        if (urgentMessages.isEmpty()) {
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        list.removeAllViews()

        val lastUrgent = urgentMessages.maxByOrNull { it.timestamp } ?: return

        val tv = android.widget.TextView(this).apply {
            val content = String(lastUrgent.content)
            val preview = if (content.length > 40) content.take(40) + "…" else content
            val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(lastUrgent.timestamp))
            text = "🚨 $preview  ·  $time"
            setTextColor(android.graphics.Color.parseColor("#FF6666"))
            textSize = 12f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(8, 6, 8, 6)
            setBackgroundResource(android.R.color.transparent)

            setOnClickListener {
                val position = messages.indexOf(lastUrgent)
                if (position >= 0) {
                    (binding.recyclerMessages.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)
                        ?.scrollToPositionWithOffset(position, 0)
                }
            }
        }
        list.addView(tv)

        binding.pinnedHeader.text = "📌 PINNED URGENT"
    }

    private fun updateUrgentUI() {
        if (urgentMode) {
            binding.buttonAppcompose.text = "🚨 URGENT"
            binding.buttonAppcompose.setBackgroundColor(0xFFFF4444.toInt())
        } else {
            binding.buttonAppcompose.text = "Send"
            binding.buttonAppcompose.setBackgroundColor(ContextCompat.getColor(this, R.color.colorPrimary))
        }
    }

    private fun checkAndStart() {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        // Notification permission for Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val allGranted = permissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

        if (!allGranted) {
            requestPermissionLauncher.launch(permissions.toTypedArray())
        } else {
            startMesh()
        }
    }

    private fun startMesh() {
        try {
            bleManager.start()
        } catch (e: SecurityException) {
            Toast.makeText(this, "Permission missing: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
