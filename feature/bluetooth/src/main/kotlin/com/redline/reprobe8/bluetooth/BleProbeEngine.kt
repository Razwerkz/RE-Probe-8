package com.redline.reprobe8.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.DeclaredPermissions
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

data class GattNotifyCharacteristic(
    val uuid: String,
    val name: String,
    val serviceUuid: String,
    val subscribed: Boolean,
)

data class GattNotificationUpdate(
    val timestampMs: Long,
    val characteristicUuid: String,
    val characteristicName: String,
    val summary: String,
    val hex: String,
)

sealed interface BleNotifyState {
    data object Connecting : BleNotifyState
    data class Ready(val characteristics: List<GattNotifyCharacteristic>) : BleNotifyState
    data class Error(val message: String) : BleNotifyState
    data object Closed : BleNotifyState
}

class BleProbeEngine(private val context: Context) {

    private fun hasPermission(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun hasScanPermissions(): Boolean =
        hasPermission(DeclaredPermissions.BLUETOOTH_SCAN) &&
            hasPermission(DeclaredPermissions.BLUETOOTH_CONNECT) &&
            hasPermission(DeclaredPermissions.ACCESS_FINE_LOCATION)

    private fun hasConnectPermission(): Boolean =
        hasPermission(DeclaredPermissions.BLUETOOTH_CONNECT)

    private fun locationScanError(): String? {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val locationEnabled = try {
            locationManager?.isLocationEnabled == true
        } catch (_: Exception) {
            false
        }
        return bluetoothScanLocationError(locationEnabled)
    }

    @Suppress("DEPRECATION")
    private fun bluetoothAdapter() =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    suspend fun scanBle(timeoutMs: Long = 5_000L): BleScanOutcome {
        if (!hasScanPermissions()) {
            return BleScanOutcome.Failure(
                "BLUETOOTH_SCAN, BLUETOOTH_CONNECT and ACCESS_FINE_LOCATION permissions are required.",
            )
        }
        locationScanError()?.let { return BleScanOutcome.Failure(it) }
        val adapter = bluetoothAdapter()
            ?: return BleScanOutcome.Failure("Bluetooth adapter is unavailable.")
        if (!adapter.isEnabled) {
            return BleScanOutcome.Failure("Bluetooth is turned off.")
        }
        val scanner = adapter.bluetoothLeScanner
            ?: return BleScanOutcome.Failure("BLE scanner is unavailable.")
        val started = SystemClock.elapsedRealtime()
        if (!BleScanGuard.tryAcquire(started)) {
            return BleScanOutcome.Throttled(BleScanGuard.retryAfterMs(started))
        }
        val found = LinkedHashMap<String, BleScanDevice>()
        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        return suspendCancellableCoroutine { continuation ->
            var finishRunnable: Runnable? = null
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    record(result)
                }

                override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                    results?.forEach(::record)
                }

                override fun onScanFailed(errorCode: Int) {
                    if (completed.compareAndSet(false, true)) {
                        finishRunnable?.let { handler.removeCallbacks(it) }
                        try {
                            scanner.stopScan(this)
                        } catch (_: Exception) {
                            // Scanner may already be stopped.
                        }
                        if (continuation.isActive) {
                            continuation.resume(BleScanOutcome.Failure("BLE scan failed with code $errorCode."))
                        }
                    }
                }

                private fun record(result: ScanResult) {
                    val device = result.device
                    val address = runCatching { device.address }.getOrNull() ?: return
                    val name = runCatching { device.name }.getOrNull() ?: result.scanRecord?.deviceName
                    val record = result.scanRecord
                    val uuids = record?.serviceUuids
                        ?.map { parcelUuid -> parcelUuid.uuid.toString() }
                        ?: emptyList()
                    val manufacturerData = buildMap {
                        val sparse = record?.manufacturerSpecificData
                        if (sparse != null) {
                            for (index in 0 until sparse.size()) {
                                put(sparse.keyAt(index), BleAdvertisementFormatter.hex(sparse.valueAt(index)))
                            }
                        }
                    }
                    val serviceData = record?.serviceData
                        ?.mapKeys { it.key.uuid.toString() }
                        ?.mapValues { BleAdvertisementFormatter.hex(it.value) }
                        ?: emptyMap()
                    val txPower = record?.txPowerLevel
                        ?: runCatching { result.txPower }.getOrNull()?.takeIf { it != 127 }
                    val connectable = runCatching { result.isConnectable }.getOrNull()
                    synchronized(found) {
                        found[address] = BleScanDevice(
                            name = name,
                            address = address,
                            rssi = result.rssi,
                            serviceUuids = uuids,
                            txPower = txPower,
                            connectable = connectable,
                            manufacturerData = manufacturerData,
                            serviceData = serviceData,
                        )
                    }
                }
            }
            val finish = Runnable {
                if (completed.compareAndSet(false, true)) {
                    try {
                        scanner.stopScan(callback)
                    } catch (_: Exception) {
                        // Scanner may already be stopped.
                    }
                    val devices = synchronized(found) { found.values.sortedByDescending { it.rssi } }
                    if (continuation.isActive) {
                        continuation.resume(
                            BleScanOutcome.Success(
                                BleScanResult(
                                    devices = devices,
                                    elapsedMs = SystemClock.elapsedRealtime() - started,
                                ),
                            ),
                        )
                    }
                }
            }
            finishRunnable = finish
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            try {
                scanner.startScan(null, settings, callback)
            } catch (error: Exception) {
                BleScanGuard.rollback(started)
                if (completed.compareAndSet(false, true) && continuation.isActive) {
                    continuation.resume(
                        BleScanOutcome.Failure("BLE scan could not start: ${error.message ?: error::class.simpleName}"),
                    )
                }
                return@suspendCancellableCoroutine
            }
            handler.postDelayed(finish, timeoutMs)
            continuation.invokeOnCancellation {
                handler.removeCallbacks(finish)
                if (completed.compareAndSet(false, true)) {
                    try {
                        scanner.stopScan(callback)
                    } catch (_: Exception) {
                        // Scanner may already be stopped.
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun scanClassic(timeoutMs: Long = 12_000L): ClassicScanOutcome {
        if (!hasScanPermissions()) {
            return ClassicScanOutcome.Failure(
                "BLUETOOTH_SCAN, BLUETOOTH_CONNECT and ACCESS_FINE_LOCATION permissions are required.",
            )
        }
        locationScanError()?.let { return ClassicScanOutcome.Failure(it) }
        val adapter = bluetoothAdapter()
            ?: return ClassicScanOutcome.Failure("Bluetooth adapter is unavailable.")
        if (!adapter.isEnabled) {
            return ClassicScanOutcome.Failure("Bluetooth is turned off.")
        }
        val started = SystemClock.elapsedRealtime()
        val found = LinkedHashMap<String, ClassicScanDevice>()
        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        return suspendCancellableCoroutine { continuation ->
            var timeout: Runnable? = null
            var classicReceiver: BroadcastReceiver? = null
            fun cleanup() {
                timeout?.let { handler.removeCallbacks(it) }
                classicReceiver?.let { receiver ->
                    try {
                        context.unregisterReceiver(receiver)
                    } catch (_: Exception) {
                        // Receiver may not have been registered.
                    }
                }
                try {
                    if (adapter.isDiscovering) adapter.cancelDiscovery()
                } catch (_: Exception) {
                    // Discovery may already be stopped.
                }
            }
            fun finish(outcome: ClassicScanOutcome) {
                if (!completed.compareAndSet(false, true)) return
                cleanup()
                if (continuation.isActive) continuation.resume(outcome)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        BluetoothDevice.ACTION_FOUND -> {
                            @Suppress("DEPRECATION")
                            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                                ?: return
                            val address = runCatching { device.address }.getOrNull() ?: return
                            val name = runCatching { device.name }.getOrNull()
                            val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                                .takeIf { it != Short.MIN_VALUE }
                                ?.toInt()
                            val deviceClass = runCatching { device.bluetoothClass?.deviceClass }.getOrNull()
                            synchronized(found) {
                                found[address] = ClassicScanDevice(
                                    name = name,
                                    address = address,
                                    rssi = rssi,
                                    deviceClass = deviceClass,
                                    className = ClassicBluetoothFormatter.deviceClassLabel(deviceClass),
                                )
                            }
                        }

                        BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                            val devices = synchronized(found) {
                                found.values.sortedWith(
                                    compareByDescending<ClassicScanDevice> { it.rssi ?: Int.MIN_VALUE }
                                        .thenBy { it.address },
                                )
                            }
                            finish(
                                ClassicScanOutcome.Success(
                                    ClassicScanResult(
                                        devices = devices,
                                        elapsedMs = SystemClock.elapsedRealtime() - started,
                                    ),
                                ),
                            )
                        }
                    }
                }
            }
            classicReceiver = receiver
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            }
            try {
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED,
                )
            } catch (error: Exception) {
                continuation.resume(
                    ClassicScanOutcome.Failure(
                        "Bluetooth Classic receiver registration failed: ${error.message ?: error::class.simpleName}",
                    ),
                )
                return@suspendCancellableCoroutine
            }
            val discoveryStarted = try {
                adapter.startDiscovery()
            } catch (error: Exception) {
                finish(ClassicScanOutcome.Failure("Bluetooth Classic discovery failed: ${error.message ?: error::class.simpleName}"))
                return@suspendCancellableCoroutine
            }
            if (!discoveryStarted) {
                finish(ClassicScanOutcome.Failure("Bluetooth Classic discovery could not start."))
                return@suspendCancellableCoroutine
            }
            val timeoutRunnable = Runnable {
                val devices = synchronized(found) {
                    found.values.sortedByDescending { it.rssi ?: Int.MIN_VALUE }
                }
                finish(
                    ClassicScanOutcome.Success(
                        ClassicScanResult(
                            devices = devices,
                            elapsedMs = SystemClock.elapsedRealtime() - started,
                        ),
                    ),
                )
            }
            timeout = timeoutRunnable
            handler.postDelayed(timeoutRunnable, timeoutMs)
            continuation.invokeOnCancellation {
                if (completed.compareAndSet(false, true)) cleanup()
            }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun exploreGatt(address: String, timeoutMs: Long = 6_000L): BleGattOutcome {
        if (!hasConnectPermission()) {
            return BleGattOutcome.Failure("BLUETOOTH_CONNECT permission is required.")
        }
        val adapter = bluetoothAdapter()
            ?: return BleGattOutcome.Failure("Bluetooth adapter is unavailable.")
        if (!adapter.isEnabled) {
            return BleGattOutcome.Failure("Bluetooth is turned off.")
        }
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
            ?: return BleGattOutcome.Failure("Invalid Bluetooth device address.")
        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        val gattRef = AtomicReference<BluetoothGatt?>(null)
        return suspendCancellableCoroutine { continuation ->
            var timeoutRunnable: Runnable? = null
            fun finish(outcome: BleGattOutcome) {
                if (!completed.compareAndSet(false, true)) return
                timeoutRunnable?.let { handler.removeCallbacks(it) }
                val gatt = gattRef.getAndSet(null)
                if (gatt != null) {
                    try {
                        gatt.disconnect()
                    } catch (_: Exception) {
                        // Disconnect is best-effort.
                    }
                    try {
                        gatt.close()
                    } catch (_: Exception) {
                        // Close is best-effort.
                    }
                }
                if (continuation.isActive) {
                    continuation.resume(outcome)
                }
            }
            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(BleGattOutcome.Failure("GATT connection failed (status $status)."))
                        return
                    }
                    when (newState) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
                            if (!started) {
                                finish(BleGattOutcome.Failure("Could not start GATT service discovery."))
                            }
                        }
                        BluetoothProfile.STATE_DISCONNECTED -> {
                            finish(BleGattOutcome.Failure("GATT disconnected before discovery completed."))
                        }
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(BleGattOutcome.Failure("GATT service discovery failed (status $status)."))
                        return
                    }
                    val lines = mutableListOf<String>()
                    val services = runCatching { gatt.services }.getOrDefault(emptyList())
                    lines += "Device: $address"
                    lines += "Services: ${services.size}"
                    services.sortedBy { it.uuid.toString() }.forEach { service ->
                        lines += "SERVICE ${GattNames.serviceName(service.uuid.toString())} · ${service.uuid}"
                        service.characteristics.sortedBy { it.uuid.toString() }.forEach { characteristic ->
                            lines += "  CHAR ${GattNames.characteristicName(characteristic.uuid.toString())} · ${characteristic.uuid}"
                            lines += "    props: ${GattNames.describeProperties(characteristic.properties)}"
                            characteristic.descriptors.forEach { descriptor ->
                                lines += "    DESC ${descriptor.uuid}"
                            }
                        }
                    }
                    if (services.isEmpty()) {
                        lines += "No GATT services exposed."
                    }
                    lines += "Read-only discovery: no reads, writes or notifications were issued."
                    finish(BleGattOutcome.Success("GATT EXPLORER", lines))
                }
            }
            timeoutRunnable = Runnable {
                finish(BleGattOutcome.Failure("GATT discovery timed out after ${timeoutMs}ms."))
            }
            handler.postDelayed(timeoutRunnable, timeoutMs)
            val gatt = try {
                device.connectGatt(
                    context,
                    false,
                    callback,
                    BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK,
                    handler,
                )
            } catch (_: Exception) {
                null
            }
            if (gatt == null) {
                finish(BleGattOutcome.Failure("Could not start GATT connection."))
                return@suspendCancellableCoroutine
            }
            gattRef.set(gatt)
            if (completed.get()) {
                try {
                    gatt.disconnect()
                } catch (_: Exception) {
                    // Already closing.
                }
                try {
                    gatt.close()
                } catch (_: Exception) {
                    // Already closing.
                }
            }
            continuation.invokeOnCancellation {
                if (completed.compareAndSet(false, true)) {
                    handler.removeCallbacks(timeoutRunnable)
                    gattRef.getAndSet(null)?.let { active ->
                        try {
                            active.disconnect()
                        } catch (_: Exception) {
                            // Already disconnected.
                        }
                        try {
                            active.close()
                        } catch (_: Exception) {
                            // Already closed.
                        }
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun readGattValues(address: String, timeoutMs: Long = 10_000L): BleGattOutcome {
        if (!hasConnectPermission()) {
            return BleGattOutcome.Failure("BLUETOOTH_CONNECT permission is required.")
        }
        val adapter = bluetoothAdapter()
            ?: return BleGattOutcome.Failure("Bluetooth adapter is unavailable.")
        if (!adapter.isEnabled) {
            return BleGattOutcome.Failure("Bluetooth is turned off.")
        }
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
            ?: return BleGattOutcome.Failure("Invalid Bluetooth device address.")
        val completed = AtomicBoolean(false)
        val handler = Handler(Looper.getMainLooper())
        val gattRef = AtomicReference<BluetoothGatt?>(null)
        return suspendCancellableCoroutine { continuation ->
            var overallTimeout: Runnable? = null
            var stepTimeout: Runnable? = null
            var awaitingReadUuid: String? = null
            val lines = mutableListOf<String>()
            val readable = mutableListOf<BluetoothGattCharacteristic>()
            var readIndex = 0

            fun cleanup() {
                overallTimeout?.let { handler.removeCallbacks(it) }
                stepTimeout?.let { handler.removeCallbacks(it) }
                val gatt = gattRef.getAndSet(null)
                if (gatt != null) {
                    try {
                        gatt.disconnect()
                    } catch (_: Exception) {
                        // Disconnect is best-effort.
                    }
                    try {
                        gatt.close()
                    } catch (_: Exception) {
                        // Close is best-effort.
                    }
                }
            }

            fun finish(outcome: BleGattOutcome) {
                if (!completed.compareAndSet(false, true)) return
                cleanup()
                if (continuation.isActive) continuation.resume(outcome)
            }

            fun readNext(gatt: BluetoothGatt) {
                if (completed.get()) return
                if (readIndex >= readable.size) {
                    lines += "Read-only: only PROPERTY_READ characteristics were read sequentially; no writes were issued."
                    finish(BleGattOutcome.Success("GATT VALUE READER", lines.toList()))
                    return
                }
                val characteristic = readable[readIndex]
                val uuid = characteristic.uuid.toString()
                awaitingReadUuid = uuid
                stepTimeout?.let { handler.removeCallbacks(it) }
                val timeout = Runnable {
                    if (completed.get() || awaitingReadUuid != uuid) return@Runnable
                    awaitingReadUuid = null
                    lines += "READ ${GattNames.characteristicName(uuid)} · $uuid"
                    lines += "  result: TIMEOUT (${READ_STEP_TIMEOUT_MS}ms)"
                    readIndex += 1
                    readNext(gatt)
                }
                stepTimeout = timeout
                handler.postDelayed(timeout, READ_STEP_TIMEOUT_MS)
                val started = try {
                    gatt.readCharacteristic(characteristic)
                } catch (_: Exception) {
                    false
                }
                if (!started) {
                    handler.removeCallbacks(timeout)
                    awaitingReadUuid = null
                    lines += "READ ${GattNames.characteristicName(uuid)} · $uuid"
                    lines += "  result: REQUEST FAILED"
                    readIndex += 1
                    readNext(gatt)
                }
            }

            fun recordRead(
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray?,
                status: Int,
            ) {
                val uuid = characteristic.uuid.toString()
                if (awaitingReadUuid != uuid) return
                awaitingReadUuid = null
                stepTimeout?.let { handler.removeCallbacks(it) }
                lines += "READ ${GattNames.characteristicName(uuid)} · $uuid"
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    val decoded = GattValueDecoder.decode(uuid, value ?: ByteArray(0))
                    lines += "  value: ${decoded.summary}"
                    lines += "  hex: ${decoded.hex}"
                } else {
                    lines += "  result: FAILED (status $status)"
                }
                readIndex += 1
                val activeGatt = gattRef.get()
                if (activeGatt != null) {
                    readNext(activeGatt)
                } else {
                    finish(BleGattOutcome.Failure("GATT connection closed during value read."))
                }
            }

            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(
                    gatt: BluetoothGatt,
                    status: Int,
                    newState: Int,
                ) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(BleGattOutcome.Failure("GATT connection failed (status $status)."))
                        return
                    }
                    when (newState) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            val started = try {
                                gatt.discoverServices()
                            } catch (_: Exception) {
                                false
                            }
                            if (!started) {
                                finish(BleGattOutcome.Failure("Could not start GATT service discovery."))
                            }
                        }

                        BluetoothProfile.STATE_DISCONNECTED -> {
                            finish(BleGattOutcome.Failure("GATT disconnected before value read completed."))
                        }
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        finish(BleGattOutcome.Failure("GATT service discovery failed (status $status)."))
                        return
                    }
                    val services = try {
                        gatt.services
                    } catch (_: Exception) {
                        emptyList()
                    }
                    services.sortedBy { it.uuid.toString() }.forEach { service ->
                        service.characteristics.sortedBy { it.uuid.toString() }.forEach { characteristic ->
                            if (
                                characteristic.properties and
                                BluetoothGattCharacteristic.PROPERTY_READ != 0
                            ) {
                                readable += characteristic
                            }
                        }
                    }
                    lines += "Device: $address"
                    lines += "Readable characteristics: ${readable.size}"
                    lines += "Sequential read timeout: ${READ_STEP_TIMEOUT_MS}ms per characteristic"
                    if (readable.isEmpty()) {
                        lines += "No readable (PROPERTY_READ) characteristics exposed."
                        lines += "Read-only: no reads or writes were issued."
                        finish(BleGattOutcome.Success("GATT VALUE READER", lines.toList()))
                    } else {
                        readNext(gatt)
                    }
                }

                override fun onCharacteristicRead(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    value: ByteArray,
                    status: Int,
                ) {
                    recordRead(characteristic, value, status)
                }

                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override fun onCharacteristicRead(
                    gatt: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    status: Int,
                ) {
                    recordRead(characteristic, characteristic.value, status)
                }
            }

            overallTimeout = Runnable {
                finish(BleGattOutcome.Failure("GATT value read timed out after ${timeoutMs}ms."))
            }
            handler.postDelayed(overallTimeout, timeoutMs)
            val gatt = try {
                device.connectGatt(
                    context,
                    false,
                    callback,
                    BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK,
                    handler,
                )
            } catch (_: Exception) {
                null
            }
            if (gatt == null) {
                finish(BleGattOutcome.Failure("Could not start GATT connection."))
                return@suspendCancellableCoroutine
            }
            gattRef.set(gatt)
            if (completed.get()) {
                try {
                    gatt.disconnect()
                } catch (_: Exception) {
                    // Already closing.
                }
                try {
                    gatt.close()
                } catch (_: Exception) {
                    // Already closing.
                }
            }
            continuation.invokeOnCancellation {
                if (completed.compareAndSet(false, true)) cleanup()
            }
        }
    }

    @Suppress("DEPRECATION")
    fun openNotifySession(address: String): BleNotifySession {
        if (!hasConnectPermission()) {
            return BleNotifySession(
                context = context,
                address = address,
                device = null,
                initialError = "BLUETOOTH_CONNECT permission is required.",
            )
        }
        val adapter = bluetoothAdapter()
        val device = adapter
            ?.takeIf { it.isEnabled }
            ?.let { activeAdapter ->
                runCatching { activeAdapter.getRemoteDevice(address) }.getOrNull()
            }
        val error = when {
            adapter == null -> "Bluetooth adapter is unavailable."
            !adapter.isEnabled -> "Bluetooth is turned off."
            device == null -> "Invalid Bluetooth device address."
            else -> null
        }
        if (error != null || device == null) {
            return BleNotifySession(
                context = context,
                address = address,
                device = null,
                initialError = error ?: "Invalid Bluetooth device address.",
            )
        }
        return BleNotifySession(context, address, device, null).also { it.connect() }
    }

    private companion object {
        const val READ_STEP_TIMEOUT_MS = 1_500L
    }
}

class BleNotifySession internal constructor(
    private val context: Context,
    val address: String,
    private val device: BluetoothDevice?,
    initialError: String?,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<BleNotifyState>(
        if (initialError != null) {
            BleNotifyState.Error(initialError)
        } else {
            BleNotifyState.Connecting
        },
    )
    val state: StateFlow<BleNotifyState> = _state.asStateFlow()
    private val _updates = MutableStateFlow<List<GattNotificationUpdate>>(emptyList())
    val updates: StateFlow<List<GattNotificationUpdate>> = _updates.asStateFlow()

    private var activeGatt: BluetoothGatt? = null
    private var connectStarted = false
    private val notifyCharacteristics = mutableListOf<BluetoothGattCharacteristic>()
    private val subscribedUuids = LinkedHashSet<String>()
    private val queue = ArrayDeque<NotifyOp>()
    private var inFlight: NotifyOp? = null
    private var connectTimeout: Runnable? = null
    private var discoveryTimeout: Runnable? = null
    private var opTimeout: Runnable? = null
    private var closeFallback: Runnable? = null
    private var closing = false
    private var finalized = false
    private var disconnected = false

    private sealed interface NotifyOp {
        val charUuid: String

        data class Cccd(
            val characteristic: BluetoothGattCharacteristic,
            override val charUuid: String,
            val enable: Boolean,
        ) : NotifyOp

        data object FinishClose : NotifyOp {
            override val charUuid: String = ""
        }
    }

    @Suppress("DEPRECATION")
    internal fun connect() {
        val target = device ?: return
        mainHandler.post {
            if (connectStarted || closing || finalized) return@post
            connectStarted = true
            _state.value = BleNotifyState.Connecting
            val callback = createCallback()
            val created = try {
                target.connectGatt(
                    context,
                    false,
                    callback,
                    BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK,
                    mainHandler,
                )
            } catch (_: Exception) {
                null
            }
            if (created == null) {
                fail("Could not start GATT connection.")
                return@post
            }
            activeGatt = created
            val timeout = Runnable {
                if (_state.value is BleNotifyState.Connecting) {
                    fail("GATT connection timed out.")
                }
            }
            connectTimeout = timeout
            mainHandler.postDelayed(timeout, CONNECT_TIMEOUT_MS)
        }
    }

    fun subscribe(characteristicUuid: String): Boolean {
        if (closing || finalized) return false
        val characteristic = notifyCharacteristics.firstOrNull {
            it.uuid.toString() == characteristicUuid
        } ?: return false
        mainHandler.post {
            if (closing || finalized) return@post
            if (subscribedUuids.contains(characteristicUuid)) return@post
            if (isPending(characteristicUuid, enable = true)) return@post
            queue.addLast(NotifyOp.Cccd(characteristic, characteristicUuid, enable = true))
            pump()
        }
        return true
    }

    fun unsubscribe(characteristicUuid: String): Boolean {
        if (closing || finalized) return false
        val characteristic = notifyCharacteristics.firstOrNull {
            it.uuid.toString() == characteristicUuid
        } ?: return false
        mainHandler.post {
            if (closing || finalized) return@post
            if (!subscribedUuids.contains(characteristicUuid)) {
                if (!isPending(characteristicUuid, enable = true)) return@post
            }
            if (isPending(characteristicUuid, enable = false)) return@post
            queue.addLast(NotifyOp.Cccd(characteristic, characteristicUuid, enable = false))
            pump()
        }
        return true
    }

    fun close() {
        mainHandler.post {
            if (closing || finalized) return@post
            closing = true
            cancelConnectTimeout()
            cancelDiscoveryTimeout()
            cancelOpTimeout()
            val active = LinkedHashSet<BluetoothGattCharacteristic>()
            active.addAll(notifyCharacteristics.filter { subscribedUuids.contains(it.uuid.toString()) })
            (inFlight as? NotifyOp.Cccd)?.let { op ->
                if (op.enable) active.add(op.characteristic)
            }
            queue.clear()
            active.forEach { characteristic ->
                val uuid = characteristic.uuid.toString()
                queue.addLast(NotifyOp.Cccd(characteristic, uuid, enable = false))
            }
            queue.addLast(NotifyOp.FinishClose)
            if (activeGatt == null || disconnected) {
                finalizeClosed()
            } else {
                pump()
            }
        }
    }

    private fun isPending(characteristicUuid: String, enable: Boolean): Boolean {
        val activeOp = inFlight
        if (activeOp is NotifyOp.Cccd && activeOp.charUuid == characteristicUuid && activeOp.enable == enable) {
            return true
        }
        return queue.any { op ->
            op is NotifyOp.Cccd && op.charUuid == characteristicUuid && op.enable == enable
        }
    }

    private fun pump() {
        if (inFlight != null || finalized) return
        val next = queue.removeFirstOrNull() ?: return
        if (next is NotifyOp.FinishClose) {
            disconnectAndClose()
            return
        }
        val op = next as NotifyOp.Cccd
        val gatt = activeGatt
        if (gatt == null || disconnected) {
            if (closing) finalizeClosed()
            return
        }
        if (op.enable && subscribedUuids.contains(op.charUuid)) {
            pump()
            return
        }
        if (!op.enable && !closing && !subscribedUuids.contains(op.charUuid)) {
            pump()
            return
        }
        val descriptor = op.characteristic.getDescriptor(CCCD_UUID)
        if (descriptor == null) {
            handleOpResult(op, success = false)
            pump()
            return
        }
        if (!setNotificationState(gatt, op.characteristic, op.enable)) {
            handleOpResult(op, success = false)
            pump()
            return
        }
        inFlight = op
        val started = writeCccd(gatt, descriptor, op.enable)
        if (!started) {
            inFlight = null
            handleOpResult(op, success = false)
            pump()
            return
        }
        val timeout = Runnable {
            if (inFlight === op) {
                inFlight = null
                handleOpResult(op, success = false)
                pump()
            }
        }
        opTimeout = timeout
        mainHandler.postDelayed(timeout, OP_TIMEOUT_MS)
    }

    private fun handleOpResult(op: NotifyOp.Cccd, success: Boolean) {
        cancelOpTimeout()
        val gatt = activeGatt
        if (success) {
            if (op.enable) {
                subscribedUuids.add(op.charUuid)
            } else {
                subscribedUuids.remove(op.charUuid)
            }
        } else if (gatt != null) {
            if (op.enable) {
                setNotificationState(gatt, op.characteristic, false)
            } else {
                setNotificationState(gatt, op.characteristic, true)
            }
        }
        if (!closing) publishReady()
    }

    private fun setNotificationState(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        enabled: Boolean,
    ): Boolean = try {
        gatt.setCharacteristicNotification(characteristic, enabled)
    } catch (_: Exception) {
        false
    }

    @Suppress("DEPRECATION")
    private fun writeCccd(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        enable: Boolean,
    ): Boolean {
        val value = if (enable) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        }
        return try {
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = value
                gatt.writeDescriptor(descriptor)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun publishReady() {
        _state.value = BleNotifyState.Ready(
            notifyCharacteristics.map { characteristic ->
                val uuid = characteristic.uuid.toString()
                GattNotifyCharacteristic(
                    uuid = uuid,
                    name = GattNames.characteristicName(uuid),
                    serviceUuid = characteristic.service?.uuid?.toString().orEmpty(),
                    subscribed = subscribedUuids.contains(uuid),
                )
            },
        )
    }

    private fun disconnectAndClose() {
        val gatt = activeGatt
        if (gatt == null || disconnected) {
            finalizeClosed()
            return
        }
        try {
            gatt.disconnect()
        } catch (_: Exception) {
            // Disconnect is best-effort.
        }
        val fallback = Runnable { finalizeClosed() }
        closeFallback = fallback
        mainHandler.postDelayed(fallback, CLOSE_GRACE_MS)
    }

    private fun fail(message: String) {
        if (finalized) return
        finalized = true
        closing = true
        removeAllCallbacks()
        val gatt = activeGatt
        activeGatt = null
        if (gatt != null) {
            try {
                gatt.disconnect()
            } catch (_: Exception) {
                // Disconnect is best-effort.
            }
            try {
                gatt.close()
            } catch (_: Exception) {
                // Close is best-effort.
            }
        }
        _state.value = BleNotifyState.Error(message)
    }

    private fun finalizeClosed() {
        if (finalized) return
        finalized = true
        closing = true
        removeAllCallbacks()
        val gatt = activeGatt
        activeGatt = null
        if (gatt != null) {
            try {
                gatt.disconnect()
            } catch (_: Exception) {
                // Disconnect is best-effort.
            }
            try {
                gatt.close()
            } catch (_: Exception) {
                // Close is best-effort.
            }
        }
        _state.value = BleNotifyState.Closed
    }

    private fun removeAllCallbacks() {
        connectTimeout = null
        discoveryTimeout = null
        opTimeout = null
        closeFallback = null
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun cancelConnectTimeout() {
        connectTimeout?.let { mainHandler.removeCallbacks(it) }
        connectTimeout = null
    }

    private fun cancelDiscoveryTimeout() {
        discoveryTimeout?.let { mainHandler.removeCallbacks(it) }
        discoveryTimeout = null
    }

    private fun cancelOpTimeout() {
        opTimeout?.let { mainHandler.removeCallbacks(it) }
        opTimeout = null
    }

    private fun handleNotification(
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray?,
    ) {
        mainHandler.post {
            if (closing || finalized) return@post
            val uuid = characteristic.uuid.toString()
            if (!subscribedUuids.contains(uuid)) return@post
            val bytes = value ?: ByteArray(0)
            val decoded = GattValueDecoder.decode(uuid, bytes)
            val update = GattNotificationUpdate(
                timestampMs = System.currentTimeMillis(),
                characteristicUuid = uuid,
                characteristicName = GattNames.characteristicName(uuid),
                summary = decoded.summary,
                hex = decoded.hex,
            )
            _updates.value = (_updates.value + update).takeLast(MAX_NOTIFICATION_UPDATES)
        }
    }

    @Suppress("DEPRECATION")
    private fun createCallback(): BluetoothGattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            mainHandler.post {
                if (activeGatt !== gatt || finalized) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    if (closing) finalizeClosed() else fail("GATT connection failed (status $status).")
                    return@post
                }
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        cancelConnectTimeout()
                        val started = try {
                            gatt.discoverServices()
                        } catch (_: Exception) {
                            false
                        }
                        if (!started) {
                            if (closing) finalizeClosed() else fail("Could not start GATT service discovery.")
                        } else {
                            val timeout = Runnable {
                                if (!closing && _state.value is BleNotifyState.Connecting) {
                                    fail("GATT service discovery timed out.")
                                }
                            }
                            discoveryTimeout = timeout
                            mainHandler.postDelayed(timeout, DISCOVERY_TIMEOUT_MS)
                        }
                    }

                    BluetoothProfile.STATE_DISCONNECTED -> {
                        disconnected = true
                        cancelDiscoveryTimeout()
                        if (closing) finalizeClosed() else fail("GATT disconnected.")
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            mainHandler.post {
                if (activeGatt !== gatt || finalized) return@post
                cancelDiscoveryTimeout()
                if (closing) {
                    queue.addLast(NotifyOp.FinishClose)
                    pump()
                    return@post
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    fail("GATT service discovery failed (status $status).")
                    return@post
                }
                notifyCharacteristics.clear()
                val services = try {
                    gatt.services
                } catch (_: Exception) {
                    emptyList()
                }
                services.sortedBy { it.uuid.toString() }.forEach { service ->
                    service.characteristics.sortedBy { it.uuid.toString() }.forEach { characteristic ->
                        if (
                            characteristic.properties and
                            BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                        ) {
                            notifyCharacteristics += characteristic
                        }
                    }
                }
                publishReady()
            }
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            mainHandler.post {
                if (activeGatt !== gatt || finalized) return@post
                val op = inFlight as? NotifyOp.Cccd ?: return@post
                if (descriptor.uuid != CCCD_UUID) return@post
                inFlight = null
                handleOpResult(op, status == BluetoothGatt.GATT_SUCCESS)
                pump()
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (activeGatt !== gatt) return
            handleNotification(characteristic, value)
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (activeGatt !== gatt) return
            handleNotification(characteristic, characteristic.value)
        }
    }

    private companion object {
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val CONNECT_TIMEOUT_MS = 6_000L
        const val DISCOVERY_TIMEOUT_MS = 6_000L
        const val OP_TIMEOUT_MS = 1_500L
        const val CLOSE_GRACE_MS = 400L
        const val MAX_NOTIFICATION_UPDATES = 200
    }
}
