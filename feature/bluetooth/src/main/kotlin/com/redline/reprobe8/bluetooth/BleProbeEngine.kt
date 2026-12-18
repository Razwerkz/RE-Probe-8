package com.redline.reprobe8.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.redline.reprobe8.plugin.DeclaredPermissions
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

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
}
