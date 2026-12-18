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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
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
        const val ACTION_END_EMERGENCY = "com.bhanu.wesafe.END_EMERGENCY"
        const val ACTION_TEST_TRANSFER = "com.bhanu.wesafe.TEST_TRANSFER"
        const val ACTION_RETRY_UPLOADS = "com.bhanu.wesafe.RETRY_UPLOADS"

        private const val NOTIF_ID = 1
        private const val DEVICE_NAME = "WeSafe_ESP32"
        private const val GATT_OP_TIMEOUT_MS = 5_000L
        private const val REQUESTED_MTU = 185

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
            ctx.stopService(Intent(ctx, BleService::class.java))
        }

        fun endEmergency(ctx: Context) {
            if (!isRunning) return
            try {
                ctx.startService(Intent(ctx, BleService::class.java).setAction(ACTION_END_EMERGENCY))
            } catch (_: Exception) {
            }
        }

        fun startTestTransfer(ctx: Context) {
            if (!isRunning) return
            try {
                ctx.startService(Intent(ctx, BleService::class.java).setAction(ACTION_TEST_TRANSFER))
            } catch (_: Exception) {
            }
        }

        fun retryUploads(ctx: Context) {
            if (isRunning) {
                try {
                    ctx.startService(Intent(ctx, BleService::class.java).setAction(ACTION_RETRY_UPLOADS))
                    return
                } catch (_: Exception) {
                }
            }
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "emergency_images")
            if (dir.exists()) {
                val oneShot = CloudUploader(ctx)
                oneShot.retryPending(dir)
            }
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
    private var negotiatedMtu = 23
    private var cccdReady = false
    private var ssidAcked = false
    private var passAcked = false
    private var credRetryCount = 0

    // --- emergency / transfer state ---
    private var emergencyActive = false
    private var testTransferActive = false
    private var suppressedLatchedPanic = false
    private var sessionPrefix = ""
    private var server: ImageHttpServer? = null
    private var pendingSsid: String? = null
    private var pendingPass: String? = null
    private val hotspot by lazy { HotspotManager(this) }
    private lateinit var uploader: CloudUploader
    private lateinit var imageDir: File
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val opTimeoutRunnable = Runnable {
        if (opBusy) {
            AppState.event("BLE operation timed out - continuing")
            opDone()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        imageDir = File(getExternalFilesDir(null) ?: filesDir, "emergency_images").apply { mkdirs() }
        uploader = CloudUploader(this)
        uploader.refreshPendingCount(imageDir)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                shutdown()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_END_EMERGENCY -> {
                if (!isRunning) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                manualResetEmergency()
                return START_STICKY
            }
            ACTION_TEST_TRANSFER -> {
                if (!isRunning) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startTestTransferSession()
                return START_STICKY
            }
            ACTION_RETRY_UPLOADS -> {
                if (!isRunning) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                AppState.event("Retrying pending Drive uploads...")
                uploader.retryPending(imageDir)
                return START_STICKY
            }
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
            uploader.watchNetwork(imageDir)
            uploader.retryPending(imageDir)
            startScan()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        shutdown()
        uploader.shutdown()
        super.onDestroy()
    }

    private fun shutdown() {
        isRunning = false
        suppressedLatchedPanic = false
        handler.removeCallbacksAndMessages(null)
        stopScan()
        endEmergency(announce = false, triggerRetry = false)
        clearGattOps()
        gatt?.let {
            try { it.disconnect(); it.close() } catch (ignored: Exception) {}
        }
        gatt = null
        panicChar = null; ssidChar = null; passChar = null
        cccdReady = false
        negotiatedMtu = 23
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
        negotiatedMtu = 23
        cccdReady = false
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
        handler.postDelayed(opTimeoutRunnable, GATT_OP_TIMEOUT_MS)
        val started = try { op() } catch (e: Exception) { false }
        if (!started) {
            handler.removeCallbacks(opTimeoutRunnable)
            opBusy = false
            drain()
        }
    }

    private fun opDone() {
        handler.removeCallbacks(opTimeoutRunnable)
        opBusy = false
        drain()
    }

    private fun clearGattOps() {
        handler.removeCallbacks(opTimeoutRunnable)
        gattOps.clear()
        opBusy = false
    }

    private fun writeDescriptorCompat(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value) == BluetoothStatusCodes.SUCCESS
        } else {
            d.value = value
            g.writeDescriptor(d)
        }
    }

    private fun writeCharacteristicCompat(
        g: BluetoothGatt,
        c: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, value, writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = writeType
            c.value = value
            g.writeCharacteristic(c)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            handler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    AppState.showConnection("Connected - discovering services...")
                    handler.postDelayed({
                        if (gatt === g) {
                            if (!g.discoverServices()) {
                                AppState.event("BLE service discovery failed to start")
                                g.disconnect()
                            }
                        }
                    }, 500)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    try { g.close() } catch (ignored: Exception) {}
                    if (gatt === g) {
                        gatt = null
                        panicChar = null; ssidChar = null; passChar = null
                        cccdReady = false
                        negotiatedMtu = 23
                        clearGattOps()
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

                // 1. Negotiate larger MTU so long hotspot SSID/passwords fit cleanly
                enqueue { g.requestMtu(REQUESTED_MTU) }

                // 2. Subscribe to panic notifications
                enqueue {
                    g.setCharacteristicNotification(panic, true)
                    val cccd = panic.getDescriptor(CCCD_UUID)
                    if (cccd == null) {
                        AppState.event("Warning: panic characteristic missing CCCD descriptor")
                        AppState.markBand(true)
                        AppState.showConnection("Connected to $DEVICE_NAME (no notify descriptor)")
                        false
                    } else {
                        writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    }
                }

                // 3. Read current panic value; if already active afterwards, push hotspot credentials
                enqueue { g.readCharacteristic(panic) }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            handler.post {
                if (gatt === g && status == BluetoothGatt.GATT_SUCCESS) {
                    negotiatedMtu = mtu
                }
                opDone()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post {
                if (gatt === g && d.uuid == CCCD_UUID) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        cccdReady = true
                        AppState.markBand(true)
                        AppState.showConnection("Connected to $DEVICE_NAME - protected")
                        AppState.event("Band connected and armed (MTU $negotiatedMtu)")
                    } else {
                        cccdReady = false
                        AppState.markBand(false)
                        AppState.showConnection("Band notify setup failed (status $status)")
                        AppState.event("Panic notification enable failed (status $status)")
                    }
                }
                opDone()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handler.post {
                if (gatt === g) {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        if (c.uuid == SSID_UUID) ssidAcked = true
                        if (c.uuid == PASS_UUID) passAcked = true
                        if (ssidAcked && passAcked) {
                            credRetryCount = 0
                            AppState.event("WiFi details sent to band")
                        }
                    } else {
                        AppState.event("BLE write failed (status $status)")
                        if ((c.uuid == SSID_UUID || c.uuid == PASS_UUID) &&
                            isTransferSessionActive() && credRetryCount < 2
                        ) {
                            credRetryCount++
                            handler.postDelayed({ pushCredentials() }, 1000L)
                        }
                    }
                }
                opDone()
            }
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            c: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleReadResult(g, c, value.copyOf(), status)
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            handleReadResult(g, c, c.value?.copyOf(), status)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            c: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotifyResult(g, c, value.copyOf())
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val bytes = c.value?.copyOf() ?: return
            handleNotifyResult(g, c, bytes)
        }
    }

    private fun handleReadResult(
        g: BluetoothGatt,
        c: BluetoothGattCharacteristic,
        bytes: ByteArray?,
        status: Int
    ) {
        handler.post {
            if (gatt === g && c.uuid == PANIC_UUID) {
                if (status == BluetoothGatt.GATT_SUCCESS && bytes != null) {
                    handlePanicValue(String(bytes, Charsets.UTF_8).trim(), fromInitialRead = true)
                }
                if (isTransferSessionActive()) {
                    pushCredentials()
                }
            }
            opDone()
        }
    }

    private fun handleNotifyResult(
        g: BluetoothGatt,
        c: BluetoothGattCharacteristic,
        bytes: ByteArray
    ) {
        if (c.uuid == PANIC_UUID) {
            handler.post {
                if (gatt === g) {
                    handlePanicValue(String(bytes, Charsets.UTF_8).trim(), fromInitialRead = false)
                }
            }
        }
    }

    private fun handlePanicValue(v: String, fromInitialRead: Boolean) {
        when (v) {
            "1" -> {
                if (fromInitialRead && suppressedLatchedPanic) {
                    AppState.event("Band still latched at '1' (suppressed after manual reset)")
                    return
                }
                suppressedLatchedPanic = false
                startEmergency()
            }
            "0" -> {
                suppressedLatchedPanic = false
                if (emergencyActive) endEmergency(announce = true)
            }
            else -> AppState.event("Unknown panic value '$v'")
        }
    }

    // ------------------------------------------------------------------ emergency & test sessions

    private fun isTransferSessionActive(): Boolean = emergencyActive || testTransferActive

    private fun startEmergency() {
        if (emergencyActive) return
        if (testTransferActive) {
            endEmergency(announce = false, triggerRetry = false)
        }
        emergencyActive = true
        sessionPrefix = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        AppState.startSession(sessionPrefix, isEmergency = true)
        AppState.event("PANIC received from band!")
        Notifications.alert(this, "Panic from your band - alerting contacts")

        acquireTransferLocks()
        sendEmergencySms()
        if (startPhotoServer()) {
            startHotspot()
        }
    }

    private fun startTestTransferSession() {
        if (emergencyActive) {
            AppState.event("Emergency already active - cannot start test transfer")
            return
        }
        if (testTransferActive) {
            pushCredentials()
            return
        }
        testTransferActive = true
        sessionPrefix = "test_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}"
        AppState.startSession(sessionPrefix, isEmergency = false)
        AppState.event("Test transfer started (hotspot + photo server, no SMS)")

        acquireTransferLocks()
        if (startPhotoServer()) {
            startHotspot()
        }
    }

    private fun manualResetEmergency() {
        val wasEmergency = emergencyActive
        val wasTest = testTransferActive
        if (!wasEmergency && !wasTest) return

        if (wasEmergency) {
            suppressedLatchedPanic = true
            tryWriteBandReset()
            AppState.event("Emergency manually reset from app")
        } else {
            AppState.event("Test photo transfer stopped")
        }
        endEmergency(announce = false)
    }

    private fun tryWriteBandReset() {
        val g = gatt ?: return
        val panic = panicChar ?: return
        val props = panic.properties
        val writeType = when {
            (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0 ->
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            else -> return
        }
        enqueue {
            writeCharacteristicCompat(g, panic, "0".toByteArray(Charsets.UTF_8), writeType)
        }
    }

    private fun endEmergency(announce: Boolean, triggerRetry: Boolean = true) {
        if (!emergencyActive && !testTransferActive) return
        val wasEmergency = emergencyActive
        emergencyActive = false
        testTransferActive = false
        AppState.clearSession()
        hotspot.stop()
        server?.stop()
        server = null
        pendingSsid = null
        pendingPass = null
        ssidAcked = false
        passAcked = false
        credRetryCount = 0
        releaseTransferLocks()
        Notifications.clearAlert(this)
        if (announce && wasEmergency) AppState.event("All clear received - emergency ended")
        if (triggerRetry) uploader.retryPending(imageDir)
    }

    private fun acquireTransferLocks() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WeSafe::TransferLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(10 * 60 * 1000L)
            }
        } catch (e: Exception) {
            AppState.event("WakeLock unavailable: ${e.message}")
        }
        try {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WifiManager::class.java)
                val mode = if (Build.VERSION.SDK_INT >= 29) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "WeSafe::WifiLock")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        } catch (e: Exception) {
            AppState.event("WifiLock unavailable: ${e.message}")
        }
    }

    private fun releaseTransferLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun startPhotoServer(): Boolean {
        server?.stop()
        server = null
        return try {
            val s = ImageHttpServer(
                dir = imageDir,
                sessionPrefix = { sessionPrefix },
                onSaved = { file ->
                    AppState.photoReceived(file.name)
                    AppState.event("Saved ${file.name}")
                    uploader.enqueue(file)
                },
                onError = { msg -> AppState.event(msg) }
            )
            s.start(15_000, false)
            server = s
            AppState.event("Photo server listening on port ${ImageHttpServer.PORT}")
            true
        } catch (e: Exception) {
            AppState.event("Photo server failed on port ${ImageHttpServer.PORT}: ${e.message}")
            false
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
        AppState.event("Emergency SMS queued for $count contact(s)")

        // follow up with a precise location if the first one was old or missing
        LocationHelper.requestFresh(this) { fresh ->
            if (!emergencyActive || fresh == null) return@requestFresh
            if (last == null || last.distanceTo(fresh) > 50f) {
                val n = SmsSender.send(
                    this, contacts,
                    "WeSafe updated location: ${LocationHelper.mapsLink(fresh)}"
                )
                AppState.event("Updated location SMS queued for $n contact(s)")
            }
        }
    }

    private fun startHotspot() {
        hotspot.start(
            onReady = { ssid, pass ->
                if (!isTransferSessionActive()) {
                    hotspot.stop()
                    return@start
                }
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
        if (!isTransferSessionActive()) return
        val ssid = pendingSsid ?: return
        val pass = pendingPass ?: return
        val g = gatt ?: return
        val ssidC = ssidChar ?: return
        val passC = passChar ?: return

        val ssidBytes = ssid.toByteArray(Charsets.UTF_8)
        val passBytes = pass.toByteArray(Charsets.UTF_8)
        val maxPayload = (negotiatedMtu - 3).coerceAtLeast(20)
        if (ssidBytes.size > maxPayload || passBytes.size > maxPayload) {
            AppState.event("Note: credentials (${ssidBytes.size}/${passBytes.size} B) exceed MTU payload ($maxPayload B)")
        }

        ssidAcked = false
        passAcked = false

        enqueue {
            writeCharacteristicCompat(g, ssidC, ssidBytes)
        }
        enqueue {
            writeCharacteristicCompat(g, passC, passBytes)
        }
    }
}
