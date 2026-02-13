package com.ncorti.kotlin.template.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ncorti.kotlin.template.app.ble.BleMeshManager
import com.ncorti.kotlin.template.app.databinding.ActivityMainBinding
import com.ncorti.kotlin.template.library.android.ToastUtil
import com.ncorti.kotlin.template.app.util.PermissionsHelper
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var bleManager: BleMeshManager
    private var urgentMode = false

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val allGranted = permissions.entries.all { it.value }
            if (allGranted) {
                startMesh()
            } else {
                Toast.makeText(this, "Permissions required for Mesh", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreateOptionsMenu(menu: android.view.Menu?): Boolean {
        menu?.add(0, 1, 0, "Show Logs")
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == 1) {
            startActivity(android.content.Intent(this, LogActivity::class.java))
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val app = application as MeshApp
        bleManager = app.bleManager

        // Setup UI
        binding.title.text = "BLE Mesh Chat"
        binding.description.text = "Connecting..."
        binding.editTextFactorial.hint = "Type a message..."

        // Generate persistent ID
        val prefs = getSharedPreferences("mesh_prefs", MODE_PRIVATE)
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
                bleManager.createAndBroadcastNewMessage(text.toByteArray(), myId, urgency)
                binding.editTextFactorial.text.clear()
                // Reset urgent mode after sending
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
