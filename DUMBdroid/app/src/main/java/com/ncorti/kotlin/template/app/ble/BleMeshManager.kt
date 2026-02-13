package com.ncorti.kotlin.template.app.ble

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ncorti.kotlin.template.app.MainActivity
import com.ncorti.kotlin.template.app.MeshApp
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import com.ncorti.kotlin.template.app.db.Message
import com.ncorti.kotlin.template.app.db.MessageRepository
import com.ncorti.kotlin.template.app.util.PermissionsHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID

@SuppressLint("MissingPermission")
class BleMeshManager(
    private val context: Context,
    private val repository: MessageRepository
) {
    val SERVICE_UUID: UUID = UUID.fromString("0000180D-0000-1000-8000-00805f9b34fb")
    val CHARACTERISTIC_UUID: UUID = UUID.fromString("00002A37-0000-1000-8000-00805f9b34fb")

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager.adapter
    private var gattServer: BluetoothGattServer? = null
    private val scope = CoroutineScope(Dispatchers.IO)
    private val connectedDevices = mutableSetOf<BluetoothGatt>()

    private val _connectionCount = kotlinx.coroutines.flow.MutableStateFlow(0)
    val connectionCount = _connectionCount.asStateFlow()
    
    // Debug Log
    private val _statusLog = kotlinx.coroutines.flow.MutableStateFlow("Ready.")
    val statusLog = _statusLog.asStateFlow()

    private fun log(msg: String) {
        Log.d("BleMesh", msg)
        _statusLog.value = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())}: $msg\n${_statusLog.value.take(500)}"
    }

    fun start() {
        if (adapter == null || !adapter.isEnabled) {
            log("BT Adapter disabled or null")
            return
        }
        log("Starting Mesh services...")
        startAdvertising()
        startServer()
        startScanning()
    }

    private fun startAdvertising() {
        val advertiser = adapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            log("Advertiser null!")
            return
        }
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setConnectable(true)
            .setTimeout(0)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        
        try {
            advertiser.startAdvertising(settings, data, object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) { log("Adv Started") }
                override fun onStartFailure(errorCode: Int) { log("Adv Failed: $errorCode") }
            })
        } catch (e: Exception) {
            log("Adv Exception: ${e.message}")
        }
    }

    private fun startScanning() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
             log("Scanner null!")
             return
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(null, settings, object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult?) {
                val device = result?.device ?: return
                val uuids = result.scanRecord?.serviceUuids
                if (uuids?.contains(ParcelUuid(SERVICE_UUID)) == true) {
                    log("Found Target: ${device.address}")
                    connectToDevice(device)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                log("Scan Failed: $errorCode")
            }
        })
        log("Scanning Started (No Filter)")
    }

    private fun connectToDevice(device: BluetoothDevice) {
        synchronized(connectedDevices) {
            if (connectedDevices.any { it.device.address == device.address }) {
                return
            }
        }
        log("Connecting to ${device.address}...")
        device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun startServer() {
        gattServer = bluetoothManager.openGattServer(context, serverCallback)
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_READ or BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        service.addCharacteristic(characteristic)
        gattServer?.addService(service)
        log("GATT Server Started")
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
            val addr = gatt?.device?.address
            if (newState == BluetoothProfile.STATE_CONNECTED && gatt != null) {
                log("Connected to $addr")
                synchronized(connectedDevices) { connectedDevices.add(gatt) }
                _connectionCount.value = connectedDevices.size
                gatt.requestMtu(512)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED && gatt != null) {
                log("Disconnected from $addr Status: $status")
                synchronized(connectedDevices) { connectedDevices.remove(gatt) }
                _connectionCount.value = connectedDevices.size
                gatt.close()
            } else {
                log("Conn State Change: $status -> $newState")
            }
        }
        override fun onMtuChanged(gatt: BluetoothGatt?, mtu: Int, status: Int) {
            gatt?.discoverServices()
        }
        override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                val characteristic = gatt?.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                if (characteristic != null) {
                    syncMessages(gatt, characteristic)
                }
            }
        }
    }

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            // Track server-side connections if needed
        }
        
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice?, requestId: Int, characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray?
        ) {
            super.onCharacteristicWriteRequest(device, requestId, characteristic, preparedWrite, responseNeeded, offset, value)
            if (characteristic?.uuid == CHARACTERISTIC_UUID && value != null) {
                handleIncomingPacket(value)
                if (responseNeeded) {
                    gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                }
            }
        }
    }

    // ── Public API ──────────────────────────────────────────────

    /**
     * Create and broadcast a new message.
     * @param senderId UUID for identity
     * @param senderName Display nickname
     * @param urgency 0 = normal, 10+ = urgent (shown red & pinned)
     */
    fun createAndBroadcastNewMessage(content: ByteArray, senderId: String, senderName: String = "", urgency: Int = 0) {
        scope.launch {
            val message = Message(content = content, senderId = senderId, senderName = senderName, urgency = urgency)
            if (!repository.exists(message.id)) {
                repository.insert(message)
                broadcastMessage(message)
            }
        }
    }

    private fun handleIncomingPacket(bytes: ByteArray) {
        scope.launch {
            try {
                val message = deserialize(bytes)
                if (!repository.exists(message.id)) {
                    Log.d("BleMesh", "New msg received: ${message.id} (urgency=${message.urgency})")
                    repository.insert(message)
                    // Show notification for urgent messages when app is in background
                    if (message.isUrgent && !MeshApp.isInForeground) {
                        showUrgentNotification(message)
                    }
                    broadcastMessage(message) 
                } else {
                    Log.d("BleMesh", "Duplicate msg ignored: ${message.id}")
                }
            } catch (e: Exception) {
                Log.e("BleMesh", "Parse error", e)
            }
        }
    }

    private fun broadcastMessage(message: Message) {
        val packet = serialize(message)
        synchronized(connectedDevices) {
            for (gatt in connectedDevices) {
                val characteristic = gatt.getService(SERVICE_UUID)?.getCharacteristic(CHARACTERISTIC_UUID)
                if (characteristic != null) {
                    writePacket(gatt, characteristic, packet)
                }
            }
        }
    }

    /**
     * Sync only RECENT messages (last 15 minutes) to a newly connected device.
     * This avoids flooding new peers with stale history.
     */
    private fun syncMessages(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        scope.launch {
            val recentMessages = repository.getRecentMessages()
            log("Syncing ${recentMessages.size} recent msgs to ${gatt.device.address}")
            for (msg in recentMessages) {
                val packet = serialize(msg)
                writePacket(gatt, characteristic, packet)
                kotlinx.coroutines.delay(150) // Pacing
            }
        }
    }

    private fun writePacket(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, packet: ByteArray) {
        if (PermissionsHelper.hasConnectPermission(context)) {
            characteristic.value = packet
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            gatt.writeCharacteristic(characteristic)
        }
    }

    @SuppressLint("MissingPermission")
    private fun showUrgentNotification(message: Message) {
        try {
            val contentText = String(message.content)
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, MeshApp.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("🚨 Urgent from ${message.senderId}")
                .setContentText(contentText)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .build()

            NotificationManagerCompat.from(context)
                .notify(message.id.hashCode(), notification)
        } catch (e: Exception) {
            Log.e("BleMesh", "Failed to show notification", e)
        }
    }

    // ── Serialization ──────────────────────────────────────────
    // Format v3: ID(36) | Timestamp(8) | Urgency(1) | SenderIdLen(1) | SenderId(N) | SenderNameLen(1) | SenderName(M) | Content(rest)
    private fun serialize(message: Message): ByteArray {
        val idBytes = message.id.toByteArray(StandardCharsets.UTF_8)
        val senderIdBytes = message.senderId.toByteArray(StandardCharsets.UTF_8)
        val senderNameBytes = message.senderName.toByteArray(StandardCharsets.UTF_8)
        val contentBytes = message.content
        
        val buffer = ByteBuffer.allocate(
            idBytes.size + 8 + 1 + 1 + senderIdBytes.size + 1 + senderNameBytes.size + contentBytes.size
        )
        buffer.put(idBytes)                                         // ID (36 bytes)
        buffer.putLong(message.timestamp)                            // Timestamp (8 bytes)
        buffer.put(message.urgency.coerceIn(0, 255).toByte())       // Urgency (1 byte)
        buffer.put(senderIdBytes.size.toByte())                      // SenderIdLen (1 byte)
        buffer.put(senderIdBytes)                                    // SenderId (N bytes)
        buffer.put(senderNameBytes.size.toByte())                    // SenderNameLen (1 byte)
        buffer.put(senderNameBytes)                                  // SenderName (M bytes)
        buffer.put(contentBytes)                                     // Content (rest)
        return buffer.array()
    }

    private fun deserialize(bytes: ByteArray): Message {
        val buffer = ByteBuffer.wrap(bytes)
        
        val idBytes = ByteArray(36)
        buffer.get(idBytes)
        val id = String(idBytes, StandardCharsets.UTF_8)
        
        var timestamp = System.currentTimeMillis()
        var urgency = 0
        
        if (buffer.remaining() > 9) {
            val readTimestamp = buffer.getLong()
            if (readTimestamp > 1577836800000L && readTimestamp < System.currentTimeMillis() + 86400000L) {
                timestamp = readTimestamp
                urgency = buffer.get().toInt() and 0xFF
            } else {
                buffer.position(36)
            }
        }
        
        // Read senderId
        val senderIdLen = buffer.get().toInt() and 0xFF
        val senderIdBytes = ByteArray(senderIdLen)
        buffer.get(senderIdBytes)
        val senderId = String(senderIdBytes, StandardCharsets.UTF_8)
        
        // Try to read senderName (v3 format) — if remaining data looks like it has nameLen + name + content
        var senderName = ""
        if (buffer.remaining() > 1) {
            val savedPos = buffer.position()
            val nameLen = buffer.get().toInt() and 0xFF
            if (nameLen <= buffer.remaining()) {
                val nameBytes = ByteArray(nameLen)
                buffer.get(nameBytes)
                senderName = String(nameBytes, StandardCharsets.UTF_8)
            } else {
                // Not v3 format, rewind
                buffer.position(savedPos)
            }
        }
        
        val contentBytes = ByteArray(buffer.remaining())
        buffer.get(contentBytes)
        
        return Message(id = id, senderId = senderId, senderName = senderName,
                       content = contentBytes, timestamp = timestamp, urgency = urgency)
    }
}
