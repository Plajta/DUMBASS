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

    /* Menu constants removed */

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
        // Setup ⋮ menu button -> Opens Settings Activity
        binding.btnMenu.setOnClickListener {
            startActivity(android.content.Intent(this, SettingsActivity::class.java))
        }

        binding.editTextFactorial.hint = "Type a message..."

        // Load or generate nickname (default = device model name)
        val prefs = getSharedPreferences("mesh_prefs", MODE_PRIVATE)
        myNickname = prefs.getString("nickname", null) ?: Build.MODEL.also {
            prefs.edit().putString("nickname", it).apply()
        }
        bleManager.currentNickname = myNickname
        // Keep a persistent unique ID for dedup (separate from display name)
        val myId = prefs.getString("user_id", null) ?: java.util.UUID.randomUUID().toString().also {
            prefs.edit().putString("user_id", it).apply()
        }
        
        // Setup RecyclerView
        val adapter = com.ncorti.kotlin.template.app.adapter.ChatAdapter(myId)
        adapter.myNickname = myNickname
        binding.recyclerMessages.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.recyclerMessages.adapter = adapter

        // Setup Send Button — tap = normal, long-press = toggle urgent mode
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

        binding.editTextFactorial.addTextChangedListener(object : android.text.TextWatcher {
             override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
             override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                 updateUrgentUI()
             }
             override fun afterTextChanged(s: android.text.Editable?) {}
        })

        // Long-press Send to toggle urgent mode
        binding.buttonAppcompose.setOnLongClickListener {
            urgentMode = !urgentMode
            updateUrgentUI()
            Toast.makeText(this, if (urgentMode) "🚨 URGENT mode ON" else "Normal mode", Toast.LENGTH_SHORT).show()
            true
        }
        
        // Update EditText background
        // Initialize button state
        updateUrgentUI()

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
                val statusColor = if (count > 0) 0xFF4CAF50.toInt() else 0xFFFFC107.toInt()
                binding.statusDot.backgroundTintList = android.content.res.ColorStateList.valueOf(statusColor)
            }
        }

        // Auto-start mesh
        checkAndStart()
    }

    override fun onResume() {
        super.onResume()
        // Reload nickname if updated in Settings
        val prefs = getSharedPreferences("mesh_prefs", MODE_PRIVATE)
        val newNick = prefs.getString("nickname", null)
        if (newNick != null && newNick != myNickname) {
            myNickname = newNick
            binding.title.text = "BLE Mesh · $myNickname"
        }
    }

    // ─── Nickname Dialog ───────────────────────────────────────
    // ─── Dialogs Moved to SettingsActivity ─────────────────────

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
        val hasText = binding.editTextFactorial.text.isNotBlank()
        binding.buttonAppcompose.isEnabled = hasText
        
        if (!hasText) {
             // Inactive state: Gray background, Gray icon
             binding.buttonAppcompose.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF333333.toInt())
             binding.buttonAppcompose.setColorFilter(0xFF888888.toInt())
        } else {
            // Active state: White icon, Blue or Red background
            if (urgentMode) {
                binding.buttonAppcompose.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFFF4757.toInt()) // Red
            } else {
                binding.buttonAppcompose.backgroundTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.colorPrimary))
            }
            binding.buttonAppcompose.setColorFilter(android.graphics.Color.WHITE)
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
