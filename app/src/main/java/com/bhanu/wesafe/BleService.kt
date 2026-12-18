package com.bhanu.wesafe

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedList
import java.util.Locale
import java.util.UUID

/**
 * The heart of the app. Runs in the background and:
 *  1. finds and connects (BLE) to the board called "WeSafe_ESP32"
 *  2. listens for the panic characteristic:  "1" = panic, "0" = all clear
 *  3. on panic: starts the photo server, texts the contacts a map link, starts a local WiFi
 *     hotspot and writes its name/password to the board so the board can send photos
 *  4. saves each photo and uploads it to Google Drive (if configured)
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleService : Service() {

    companion object {
        const val ACTION_START = "com.bhanu.wesafe.START"
        const val ACTION_STOP = "com.bhanu.wesafe.STOP"
        private const val NOTIF_ID = 1
        private const val DEVICE_NAME = "WeSafe_ESP32"

        // must match firmware/firmware.ino
        val SERVICE_UUID: UUID = UUID.fromString("4fafc201-1fb5-459e-8fcc-c5c9c331914b")
        val PANIC_UUID: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a8")
        val SSID_UUID: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26a9")
        val PASS_UUID: UUID = UUID.fromString("beb5483e-36e1-4688-b7f5-ea07361b26aa")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        @Volatile var isRunning = false

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, BleService::class.java).setAction(ACTION_START))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, BleService::class.java).setAction(ACTION_STOP))
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    // --- BLE state (touched on the main thread only) ---
    private var gatt: BluetoothGatt? = null
    private var panicChar: BluetoothGattCharacteristic? = null
    private var ssidChar: BluetoothGattCharacteristic? = null
    private var passChar: BluetoothGattCharacteristic? = null
    private var scanning = false
    private val gattOps = LinkedList<() -> Boolean>()
    private var opBusy = false

    // --- emergency state ---
    private var emergencyActive = false
    private var sessionPrefix = ""
    private var server: ImageHttpServer? = null
    private var pendingSsid: String? = null
    private var pendingPass: String? = null
    private val hotspot by lazy { HotspotManager(this) }
    private lateinit var uploader: CloudUploader
    private lateinit var imageDir: File

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        imageDir = File(getExternalFilesDir(null) ?: filesDir, "emergency_images").apply { mkdirs() }
        uploader = CloudUploader(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val n = Notifications.service(this, "Watching for your WeSafe band")
            if (Build.VERSION.SDK_INT >= 29) {
                var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                startForeground(NOTIF_ID, n, type)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (e: Exception) {
            AppState.event("Could not start background service: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!isRunning) {
            isRunning = true
            AppState.event("Protection started")
            uploader.retryPending(imageDir)
            startScan()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        isRunning = false
        handler.removeCallbacksAndMessages(null)
        stopScan()
        endEmergency(announce = false)
        gattOps.clear()
        opBusy = false
        gatt?.let {
            try { it.disconnect(); it.close() } catch (ignored: Exception) {}
        }
        gatt = null
        panicChar = null; ssidChar = null; passChar = null
        AppState.markBand(false)
        AppState.showConnection("Protection is off")
    }

    // ------------------------------------------------------------------ scanning

    private fun hasBlePermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun retryScanLater(ms: Long) {
        handler.postDelayed({ startScan() }, ms)
    }

    private fun startScan() {
        if (!isRunning || gatt != null || scanning) return
        if (!hasBlePermissions()) {
            AppState.showConnection("Bluetooth permission missing")
            return
        }
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            AppState.showConnection("Bluetooth is off - turn it on")
            retryScanLater(5000)
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            retryScanLater(5000)
            return
        }
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build(),
            ScanFilter.Builder().setDeviceName(DEVICE_NAME).build()
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
        try {
            scanner.startScan(filters, settings, scanCallback)
            scanning = true
            AppState.showConnection("Searching for $DEVICE_NAME...")
        } catch (e: Exception) {
            AppState.event("Scan error: ${e.message}")
            retryScanLater(5000)
        }
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try {
            getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (ignored: Exception) {
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handler.post {
                if (isRunning && gatt == null && scanning) {
                    stopScan()
                    connect(result.device)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            handler.post {
                scanning = false
                AppState.event("Scan failed (code $errorCode), retrying")
                retryScanLater(5000)
            }
        }
    }

    private fun connect(device: BluetoothDevice) {
        AppState.showConnection("Connecting to ${device.name ?: DEVICE_NAME}...")
        gatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    // ------------------------------------------------------------------ GATT operation queue
    // Android allows only one BLE operation at a time, so everything goes through this queue.

    private fun enqueue(op: () -> Boolean) {
        gattOps.add(op)
        drain()
    }

    private fun drain() {
        if (opBusy) return
        val op = gattOps.poll() ?: return
        opBusy = true
        val started = try { op() } catch (e: Exception) { false }
        if (!started) {
            opBusy = false
            drain()
        }
    }

    private fun opDone() {
        opBusy = false
        drain()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    AppState.showConnection("Connected - setting up...")
                    handler.postDelayed({ if (gatt === g) g.discoverServices() }, 600)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    try { g.close() } catch (ignored: Exception) {}
                    if (gatt === g) {
                        gatt = null
                        panicChar = null; ssidChar = null; passChar = null
                        gattOps.clear()
                        opBusy = false
                    }
                    AppState.markBand(false)
                    if (isRunning) {
                        AppState.showConnection("Band disconnected - searching again...")
                        retryScanLater(2000)
                    }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post {
                if (gatt !== g) return@post
                val service = g.getService(SERVICE_UUID)
                if (status != BluetoothGatt.GATT_SUCCESS || service == null) {
                    AppState.event("WeSafe service not found on the device")
                    g.disconnect()
                    return@post
                }
                panicChar = service.getCharacteristic(PANIC_UUID)
                ssidChar = service.getCharacteristic(SSID_UUID)
                passChar = service.getCharacteristic(PASS_UUID)
                val panic = panicChar
                if (panic == null) {
                    AppState.event("Panic characteristic missing")
                    g.disconnect()
                    return@post
                }

                // subscribe to panic notifications, then read the current value
                enqueue {
                    g.setCharacteristicNotification(panic, true)
                    val cccd = panic.getDescriptor(CCCD_UUID)
                    if (cccd == null) {
                        false
                    } else {
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        g.writeDescriptor(cccd)
                    }
                }
                enqueue { g.readCharacteristic(panic) }

                AppState.markBand(true)
                AppState.showConnection("Connected to $DEVICE_NAME - protected")
                AppState.event("Band connected")
                pushCredentials() // in case an emergency is already running
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { opDone() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (status != BluetoothGatt.GATT_SUCCESS) AppState.event("BLE write failed (status $status)")
                opDone()
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            val bytes = c.value?.copyOf()
            handler.post {
                if (status == BluetoothGatt.GATT_SUCCESS && c.uuid == PANIC_UUID && bytes != null) {
                    handlePanicValue(String(bytes, Charsets.UTF_8).trim())
                }
                opDone()
            }
        }

        // called for notifications (older API signature; newer Android calls this one too)
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val bytes = c.value?.copyOf() ?: return
            if (c.uuid == PANIC_UUID) {
                handler.post { handlePanicValue(String(bytes, Charsets.UTF_8).trim()) }
            }
        }
    }

    private fun handlePanicValue(v: String) {
        when (v) {
            "1" -> startEmergency()
            "0" -> if (emergencyActive) endEmergency(announce = true)
            else -> AppState.event("Unknown panic value '$v'")
        }
    }

    // ------------------------------------------------------------------ emergency

    private fun startEmergency() {
        if (emergencyActive) return
        emergencyActive = true
        AppState.markEmergency(true)
        sessionPrefix = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        AppState.event("PANIC received from band!")
        Notifications.alert(this, "Panic from your band - alerting contacts")

        startPhotoServer()
        sendEmergencySms()
        startHotspot()
    }

    private fun endEmergency(announce: Boolean) {
        if (!emergencyActive) return
        emergencyActive = false
        AppState.markEmergency(false)
        hotspot.stop()
        server?.stop()
        server = null
        pendingSsid = null
        pendingPass = null
        Notifications.clearAlert(this)
        if (announce) AppState.event("All clear received - emergency ended")
        uploader.retryPending(imageDir)
    }

    private fun startPhotoServer() {
        try {
            val s = ImageHttpServer(
                imageDir,
                { sessionPrefix },
                { file ->
                    AppState.photoReceived()
                    uploader.enqueue(file)
                }
            )
            s.start(15_000, false)
            server = s
            AppState.event("Photo server listening on port ${ImageHttpServer.PORT}")
        } catch (e: Exception) {
            AppState.event("Photo server failed: ${e.message}")
        }
    }

    private fun sendEmergencySms() {
        val contacts = Prefs.contacts(this)
        if (contacts.isEmpty()) {
            AppState.event("No emergency contacts saved!")
            return
        }
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            AppState.event("SMS permission missing - cannot alert contacts")
            return
        }
        val last = LocationHelper.lastKnown(this)
        val text = if (last != null) {
            "EMERGENCY! I need help. My location: ${LocationHelper.mapsLink(last)} (sent by WeSafe)"
        } else {
            "EMERGENCY! I need help. My location is not available yet, an update may follow. (sent by WeSafe)"
        }
        val count = SmsSender.send(this, contacts, text)
        AppState.event("Emergency SMS sent to $count contact(s)")

        // follow up with a precise location if the first one was old or missing
        LocationHelper.requestFresh(this) { fresh ->
            if (!emergencyActive || fresh == null) return@requestFresh
            if (last == null || last.distanceTo(fresh) > 50f) {
                val n = SmsSender.send(
                    this, contacts,
                    "WeSafe updated location: ${LocationHelper.mapsLink(fresh)}"
                )
                AppState.event("Updated location sent to $n contact(s)")
            }
        }
    }

    private fun startHotspot() {
        hotspot.start(
            onReady = { ssid, pass ->
                pendingSsid = ssid
                pendingPass = pass
                AppState.event("Hotspot ready: $ssid")
                pushCredentials()
            },
            onFail = { why -> AppState.event("Hotspot failed: $why") }
        )
    }

    /** Writes the hotspot name and password to the board (if both are available and the band is connected). */
    private fun pushCredentials() {
        if (!emergencyActive) return
        val ssid = pendingSsid ?: return
        val pass = pendingPass ?: return
        val g = gatt ?: return
        val ssidC = ssidChar ?: return
        val passC = passChar ?: return

        enqueue {
            ssidC.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            ssidC.value = ssid.toByteArray(Charsets.UTF_8)
            g.writeCharacteristic(ssidC)
        }
        enqueue {
            passC.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            passC.value = pass.toByteArray(Charsets.UTF_8)
            g.writeCharacteristic(passC)
        }
        AppState.event("WiFi details sent to band")
    }
}
