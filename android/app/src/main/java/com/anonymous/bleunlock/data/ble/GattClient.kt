package com.anonymous.bleunlock.data.ble

import android.annotation.SuppressLint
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
import android.os.Build
import com.anonymous.bleunlock.data.crypto.toHex
import com.anonymous.bleunlock.domain.interfaces.BleLink
import com.anonymous.bleunlock.domain.interfaces.BleRadio
import com.anonymous.bleunlock.domain.interfaces.ConnectPhase
import com.anonymous.bleunlock.domain.interfaces.Logger
import com.anonymous.bleunlock.domain.interfaces.ScanHandle
import com.anonymous.bleunlock.domain.models.BleDevice
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

private const val CONNECT_TIMEOUT_MS = 10_000L
private const val BLE_OP_TIMEOUT_MS = 5_000L
private const val BLE_DISCOVERY_TIMEOUT_MS = 10_000L
private const val MTU_REQUEST = 247

/** Pause after tearing down a GATT link before opening a new one, so `BluetoothGatt.close()` releases the client slot (avoids GATT 133). */
private const val RECONNECT_COOLDOWN_MS = 300L

/** Delays grow per consecutive connect failure so the Android stack recovers between attempts. */
private val CONNECT_RETRY_DELAYS_MS = longArrayOf(1_000, 2_000, 4_000)

private val YC_NAME = Regex("^YC[0-9A-F]{12}$", RegexOption.IGNORE_CASE)

class BleException(message: String) : Exception(message)

/** The GATT API rejected the write synchronously — the command was never submitted. Safe to retry. */
class BleWriteRejectedException(message: String) : Exception(message)

/** The write was submitted but its ATT outcome is unknown (timeout or callback error). */
class BleWriteAmbiguousException(message: String) : Exception(message)

private fun normalizeId(value: String): String = value.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }

private fun matchesYcLock(result: ScanResult): Boolean {
    val name = result.scanRecord?.deviceName ?: result.device.name ?: return false
    return YC_NAME.matches(name)
}

private fun matchesBleId(result: ScanResult, bleId: String): Boolean {
    val target = normalizeId(bleId)
    if (target.isEmpty()) return false
    val fields = listOfNotNull(result.device.address, result.scanRecord?.deviceName, result.device.name)
    return fields.any { value ->
        val normalized = normalizeId(value)
        normalized == target || normalized.contains(target)
    }
}

/**
 * Concrete BLE radio backed by `BluetoothLeScanner` + `BluetoothGatt`. Scanning
 * is shared; every `openConnection` returns a link owned by the caller.
 */
@SuppressLint("MissingPermission")
class GattClient(
    private val context: Context,
    private val logger: Logger?,
) : BleRadio {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val _adapterOn = MutableStateFlow(adapter?.isEnabled == true)
    override val adapterOn: StateFlow<Boolean> = _adapterOn

    /** Live links per device, for replacement teardown only. Owners close their own links. */
    private val links = ConcurrentHashMap<String, GattConnection>()

    /** Serializes connect/teardown per device id — a connect racing a teardown leaks Android GATT client slots. */
    private val connectChains = ConcurrentHashMap<String, Mutex>()
    private var consecutiveConnectFailures = 0

    /** Every active scan's stop handle (finding 19): `stopScanNow` halts ALL of them (used when a connect needs the radio); owners stop their own. */
    private val activeScanStops = ConcurrentHashMap.newKeySet<() -> Unit>()

    init {
        context.registerReceiver(
            object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                        _adapterOn.value = adapter?.isEnabled == true
                    }
                }
            },
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
        )
    }

    // ------------------------------------------------------------ scanning

    override suspend fun scanAndFind(bleId: String, timeoutMs: Long): BleDevice {
        logger?.info("BLE: scanning for $bleId (timeout ${timeoutMs}ms)")
        val deferred = CompletableDeferred<BleDevice>()
        val seen = mutableSetOf<String>()
        try {
            runScan(timeoutMs, "BLE: $bleId not found within ${timeoutMs}ms") { result, stop ->
                if (seen.add(result.device.address) && seen.size <= 20) {
                    logger?.info("BLE: saw ${describe(result)}")
                }
                if (matchesBleId(result, bleId)) {
                    logger?.ok("BLE: found ${result.scanRecord?.deviceName ?: result.device.address} rssi=${result.rssi}")
                    deferred.complete(result.toBleDevice())
                    stop()
                }
            }
        } catch (error: Exception) {
            deferred.completeExceptionally(error)
        }
        if (!deferred.isCompleted) {
            deferred.completeExceptionally(BleException("BLE: $bleId not found — the scan ended without hearing it"))
        }
        return deferred.await()
    }

    override suspend fun scanForYcLocks(
        timeoutMs: Long,
        onUpdate: ((devices: List<BleDevice>) -> Unit)?,
    ): List<BleDevice> {
        logger?.info("BLE: scanning for nearby YC locks (timeout ${timeoutMs}ms)")
        val found = LinkedHashMap<String, BleDevice>()
        val strongest = HashMap<String, Int>()
        val lock = Any()

        fun snapshot(): List<BleDevice> = synchronized(lock) {
            found.values.sortedByDescending { it.rssi ?: Int.MIN_VALUE }
        }

        runScan(timeoutMs, null) { result, _ ->
            if (!matchesYcLock(result)) return@runScan
            val rssi = result.rssi
            val name = result.scanRecord?.deviceName ?: result.device.name
            synchronized(lock) {
                val previous = found[result.device.address]
                val prevRssi = strongest[result.device.address] ?: Int.MIN_VALUE
                val isNew = previous == null
                val nameArrived = previous?.name == null && name != null
                if (!isNew && !nameArrived && rssi < prevRssi) return@runScan
                if (isNew) logger?.info("BLE: saw YC lock ${describe(result)}")
                strongest[result.device.address] = maxOf(prevRssi, rssi)
                found[result.device.address] = BleDevice(
                    id = result.device.address,
                    name = name ?: previous?.name,
                    rssi = if (rssi >= prevRssi) rssi else previous?.rssi ?: rssi,
                )
            }
            onUpdate?.invoke(snapshot())
        }
        val sorted = snapshot()
        logger?.info("BLE: found ${sorted.size} YC lock${if (sorted.size == 1) "" else "s"} nearby")
        return sorted
    }

    override fun stopScanNow() {
        for (stop in activeScanStops) {
            try {
                stop()
            } catch (error: Exception) {
                logger?.warn("BLE: stop scan failed (${error.message})")
            }
        }
    }

    override suspend fun watchYcLocks(
        windowMs: Long,
        onUpdate: (devices: List<BleDevice>) -> Unit,
    ): ScanHandle {
        val seen = HashMap<String, Pair<BleDevice, Long>>()
        val lock = Any()
        var stopped = false

        fun snapshot(): List<BleDevice> = synchronized(lock) {
            val cutoff = System.currentTimeMillis() - windowMs
            val iterator = seen.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value.second < cutoff) iterator.remove()
            }
            seen.values.map { it.first }.sortedByDescending { it.rssi ?: Int.MIN_VALUE }
        }

        val scanJob = scope.launch {
            runScan(Long.MAX_VALUE, null) { result, _ ->
                if (!matchesYcLock(result)) return@runScan
                synchronized(lock) {
                    if (!stopped) {
                        val name = result.scanRecord?.deviceName ?: result.device.name
                        val previous = seen[result.device.address]?.first
                        seen[result.device.address] = BleDevice(
                            id = result.device.address,
                            name = name ?: previous?.name,
                            rssi = result.rssi,
                        ) to System.currentTimeMillis()
                    }
                }
                onUpdate(snapshot())
            }
        }
        logger?.info("BLE: watching nearby YC locks, dropping any quiet for ${windowMs}ms")

        val pruneJob = scope.launch {
            while (true) {
                delay(2_000)
                synchronized(lock) { if (stopped) return@launch }
                onUpdate(snapshot())
            }
        }

        return object : ScanHandle {
            override suspend fun stop() {
                synchronized(lock) {
                    if (stopped) return
                    stopped = true
                }
                pruneJob.cancel()
                stopScanNow()
                scanJob.join()
                logger?.info("BLE: stopped watching nearby YC locks")
            }
        }
    }

    /**
     * Runs a scan until the timeout elapses or `finished` completes early.
     * `onResult` runs for every advertisement; call its `stop()` to end early.
     */
    private suspend fun runScan(
        timeoutMs: Long,
        timeoutError: String?,
        onResult: (result: ScanResult, stop: () -> Unit) -> Unit,
    ) {
        val bluetoothAdapter = adapter ?: throw BleException("Bluetooth is unavailable")
        if (!bluetoothAdapter.isEnabled) throw BleException("Bluetooth is off")
        val scanner = bluetoothAdapter.bluetoothLeScanner ?: throw BleException("BLE scanner is unavailable")

        val finished = CompletableDeferred<Unit>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!finished.isActive) return
                onResult(result) { finished.complete(Unit) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (result in results) onScanResult(0, result)
            }

            override fun onScanFailed(errorCode: Int) {
                logger?.error("BLE: scan failed (code=$errorCode)")
                finished.complete(Unit)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        var stopped = false
        val stop: () -> Unit = stop@{
            if (stopped) return@stop
            stopped = true
            try {
                scanner.stopScan(callback)
            } catch (error: Exception) {
                logger?.warn("BLE: stop scan failed (${error.message})")
            }
        }
        val finishScan: () -> Unit = { finished.complete(Unit) }
        activeScanStops.add(finishScan)

        try {
            scanner.startScan(null, settings, callback)
        } catch (error: Exception) {
            activeScanStops.remove(finishScan)
            throw BleException("BLE: failed to start scan (${error.message})")
        }
        try {
            withTimeout(timeoutMs) { finished.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            if (timeoutError != null) throw BleException(timeoutError)
        } finally {
            stop()
            activeScanStops.remove(finishScan)
        }
    }

    // ------------------------------------------------------------ connections

    override suspend fun openConnection(deviceId: String, onPhase: (ConnectPhase) -> Unit): BleLink {
        val mutex = connectChains.getOrPut(deviceId) { Mutex() }
        return mutex.withLock {
            if (consecutiveConnectFailures > 0) {
                val backoff = CONNECT_RETRY_DELAYS_MS[
                    (consecutiveConnectFailures - 1).coerceAtMost(CONNECT_RETRY_DELAYS_MS.size - 1),
                ]
                logger?.info("BLE: backing off ${backoff}ms before connect $deviceId ($consecutiveConnectFailures consecutive failures)")
                delay(backoff)
            }
            try {
                openOnce(deviceId, onPhase)
            } catch (error: Exception) {
                consecutiveConnectFailures += 1
                throw error
            }
        }
    }

    /** One connect attempt: tear down any previous link, connect, MTU, discover. */
    private suspend fun openOnce(deviceId: String, onPhase: (ConnectPhase) -> Unit): BleLink {
        val bluetoothAdapter = adapter ?: throw BleException("Bluetooth is unavailable")
        val device = try {
            bluetoothAdapter.getRemoteDevice(deviceId)
        } catch (error: IllegalArgumentException) {
            throw BleException("Unknown device $deviceId")
        }
        val started = System.currentTimeMillis()
        logger?.cmd("BLE: connect $deviceId timeout=${CONNECT_TIMEOUT_MS}ms")

        links.remove(deviceId)?.let { previous ->
            logger?.warn("BLE: replacing the previous link to $deviceId")
            previous.close("replaced by a new connection")
            delay(RECONNECT_COOLDOWN_MS)
        }

        onPhase(ConnectPhase.CONNECTING)
        val connection = GattConnection(context, device, logger) {
            if (links[deviceId] === it) links.remove(deviceId)
        }
        links[deviceId] = connection
        try {
            connection.connect(CONNECT_TIMEOUT_MS)
            connection.requestMtu(MTU_REQUEST, BLE_OP_TIMEOUT_MS)
            onPhase(ConnectPhase.DISCOVERING)
            connection.discover(BLE_DISCOVERY_TIMEOUT_MS)
        } catch (error: Exception) {
            connection.close("connect failed: ${error.message}")
            if (links[deviceId] === connection) links.remove(deviceId)
            throw error
        }
        consecutiveConnectFailures = 0
        logger?.ok("BLE: connected $deviceId in ${System.currentTimeMillis() - started}ms")
        return connection
    }

    private fun describe(result: ScanResult): String {
        val name = result.scanRecord?.deviceName ?: result.device.name ?: "-"
        return "name=$name id=${result.device.address} rssi=${result.rssi}"
    }

    private fun ScanResult.toBleDevice(): BleDevice = BleDevice(
        id = device.address,
        name = scanRecord?.deviceName ?: device.name,
        rssi = rssi,
    )
}

/**
 * One `BluetoothGatt` link. Every operation is serialized on `opMutex` (Android
 * requires waiting for each GATT callback before issuing the next operation)
 * and bounded by a timeout so a wedged stack fails as a link drop instead of
 * stalling the engine's command stream forever.
 */
@SuppressLint("MissingPermission")
class GattConnection(
    private val context: Context,
    private val device: BluetoothDevice,
    private val logger: Logger?,
    private val onClosed: (GattConnection) -> Unit = {},
) : BleLink {

    override val deviceId: String = device.address

    private val opMutex = Mutex()
    private var gatt: BluetoothGatt? = null
    private var connectResult: CompletableDeferred<Unit>? = null
    private var servicesResult: CompletableDeferred<Unit>? = null
    private var mtuResult: CompletableDeferred<Int>? = null
    private var writeResult: CompletableDeferred<Unit>? = null
    private var descriptorResult: CompletableDeferred<Unit>? = null
    private var closed = false
    private var connectedOnce = false

    override var onDropped: ((reason: String) -> Unit)? = null

    private val notificationsByUuid = ConcurrentHashMap<UUID, (bytes: ByteArray) -> Unit>()

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedOnce = true
                    connectResult?.complete(Unit)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    val reason = "GATT disconnected (status=$status)"
                    connectResult?.completeExceptionally(BleException(reason))
                    servicesResult?.completeExceptionally(BleException(reason))
                    writeResult?.completeExceptionally(BleException(reason))
                    descriptorResult?.completeExceptionally(BleException(reason))
                    mtuResult?.completeExceptionally(BleException(reason))
                    if (connectedOnce && !closed) {
                        closed = true
                        logger?.warn("BLE: link dropped for ${device.address} ($reason)")
                        onDropped?.invoke(reason)
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                logDiscovered(gatt)
                servicesResult?.complete(Unit)
            } else {
                servicesResult?.completeExceptionally(BleException("Service discovery failed (status=$status)"))
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mtuResult?.complete(mtu)
            } else {
                mtuResult?.completeExceptionally(BleException("MTU negotiation failed (status=$status)"))
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                writeResult?.complete(Unit)
            } else {
                // The write went on the wire; its outcome is unknown.
                writeResult?.completeExceptionally(BleWriteAmbiguousException("Write failed (status=$status)"))
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                descriptorResult?.complete(Unit)
            } else {
                descriptorResult?.completeExceptionally(BleException("Descriptor write failed (status=$status)"))
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            deliver(characteristic.uuid, characteristic.value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            deliver(characteristic.uuid, value)
        }
    }

    private fun deliver(uuid: UUID, bytes: ByteArray?) {
        if (bytes == null) return
        logger?.cmd("BLE: recv ${bytes.size} bytes on $uuid hex=${bytes.toHex()}")
        notificationsByUuid[uuid]?.invoke(bytes)
    }

    suspend fun connect(timeoutMs: Long) {
        opMutex.withLock {
            val deferred = CompletableDeferred<Unit>()
            connectResult = deferred
            // TRANSPORT_LE + explicit PHY: the only reliable way to reach these locks.
            val created = device.connectGatt(
                context,
                false,
                callback,
                BluetoothDevice.TRANSPORT_LE,
                BluetoothDevice.PHY_LE_1M_MASK,
            ) ?: throw BleException("connectGatt returned null for ${device.address}")
            gatt = created
            withTimeout(timeoutMs) { deferred.await() }
        }
    }

    suspend fun requestMtu(mtu: Int, timeoutMs: Long) {
        opMutex.withLock {
            val link = gatt ?: throw BleException("Not connected")
            val deferred = CompletableDeferred<Int>()
            mtuResult = deferred
            if (!link.requestMtu(mtu)) {
                mtuResult = null
                logger?.warn("BLE: MTU request was rejected locally — continuing at the default MTU")
                return
            }
            try {
                val negotiated = withTimeout(timeoutMs) { deferred.await() }
                logger?.cmd("BLE: MTU $negotiated")
            } catch (error: Exception) {
                logger?.warn("BLE: MTU negotiation failed (${error.message})")
            }
        }
    }

    suspend fun discover(timeoutMs: Long) {
        opMutex.withLock {
            val link = gatt ?: throw BleException("Not connected")
            refreshGattCache(link)
            val deferred = CompletableDeferred<Unit>()
            servicesResult = deferred
            logger?.cmd("BLE: discover services/characteristics")
            if (!link.discoverServices()) {
                servicesResult = null
                throw BleException("discoverServices was rejected locally")
            }
            withTimeout(timeoutMs) { deferred.await() }
        }
    }

    override suspend fun enableNotifications(
        serviceUuid: String,
        characteristicUuid: String,
        onData: (bytes: ByteArray) -> Unit,
    ) {
        opMutex.withLock {
            val link = gatt ?: throw BleException("Not connected")
            val characteristic = characteristic(link, serviceUuid, characteristicUuid)
            notificationsByUuid[characteristic.uuid] = onData
            if (!link.setCharacteristicNotification(characteristic, true)) {
                notificationsByUuid.remove(characteristic.uuid)
                throw BleException("setCharacteristicNotification was rejected locally")
            }
            val descriptor = characteristic.getDescriptor(CCCD_UUID)
                ?: throw BleException("CCCD missing on $characteristicUuid")
            val deferred = CompletableDeferred<Unit>()
            descriptorResult = deferred
            writeDescriptor(link, descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            withTimeout(BLE_OP_TIMEOUT_MS) { deferred.await() }
        }
    }

    override suspend fun write(serviceUuid: String, characteristicUuid: String, bytes: ByteArray, withResponse: Boolean) {
        opMutex.withLock {
            val link = gatt ?: throw BleWriteRejectedException("Not connected")
            val characteristic = try {
                characteristic(link, serviceUuid, characteristicUuid)
            } catch (error: BleException) {
                throw BleWriteRejectedException(error.message ?: "characteristic missing")
            }
            val deferred = CompletableDeferred<Unit>()
            writeResult = deferred
            val type = if (withResponse) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            writeCharacteristic(link, characteristic, bytes, type)
            // ATT-completion deadline only; the application reply has its own.
            try {
                withTimeout(BLE_OP_TIMEOUT_MS) { deferred.await() }
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                throw BleWriteAmbiguousException("ATT completion timed out after ${BLE_OP_TIMEOUT_MS}ms")
            }
        }
    }

    override fun close(reason: String) {
        closed = true
        onDropped = null
        onClosed(this)
        val link = gatt ?: return
        gatt = null
        try {
            link.disconnect()
        } catch (error: Exception) {
            logger?.warn("BLE: gatt.disconnect failed (${error.message})")
        }
        try {
            link.close()
        } catch (error: Exception) {
            logger?.warn("BLE: gatt.close failed (${error.message})")
        }
        val failure = BleException("Link closed ($reason)")
        connectResult?.completeExceptionally(failure)
        servicesResult?.completeExceptionally(failure)
        writeResult?.completeExceptionally(failure)
        descriptorResult?.completeExceptionally(failure)
        mtuResult?.completeExceptionally(failure)
    }

    private fun characteristic(link: BluetoothGatt, serviceUuid: String, characteristicUuid: String): BluetoothGattCharacteristic {
        val service = link.getService(UUID.fromString(serviceUuid))
            ?: throw BleException("Service $serviceUuid not found on ${device.address}")
        return service.getCharacteristic(UUID.fromString(characteristicUuid))
            ?: throw BleException("Characteristic $characteristicUuid not found on ${device.address}")
    }

    private fun writeDescriptor(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = link.writeDescriptor(descriptor, value)
            if (status != BluetoothStatusCodes.SUCCESS) {
                descriptorResult?.completeExceptionally(BleException("writeDescriptor rejected (status=$status)"))
                descriptorResult = null
            }
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            if (!link.writeDescriptor(descriptor)) {
                descriptorResult?.completeExceptionally(BleException("writeDescriptor was rejected locally"))
                descriptorResult = null
            }
        }
    }

    private fun writeCharacteristic(
        link: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray,
        type: Int,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = link.writeCharacteristic(characteristic, bytes, type)
            if (status != BluetoothStatusCodes.SUCCESS) {
                writeResult = null
                throw BleWriteRejectedException("writeCharacteristic rejected (status=$status)")
            }
        } else {
            @Suppress("DEPRECATION")
            characteristic.writeType = type
            @Suppress("DEPRECATION")
            characteristic.value = bytes
            @Suppress("DEPRECATION")
            if (!link.writeCharacteristic(characteristic)) {
                writeResult = null
                throw BleWriteRejectedException("writeCharacteristic was rejected locally")
            }
        }
    }

    private fun logDiscovered(gatt: BluetoothGatt) {
        try {
            for (service in gatt.services) {
                logger?.cmd("BLE: service ${service.uuid}")
                for (c in service.characteristics) {
                    val flags = buildString {
                        append(if (c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) 'R' else '-')
                        append(if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) 'W' else '-')
                        append(if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) 'w' else '-')
                        append(if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) 'N' else '-')
                        append(if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) 'I' else '-')
                    }
                    logger?.cmd("BLE:   char ${c.uuid} [$flags]")
                }
            }
        } catch (error: Exception) {
            logger?.warn("BLE: failed to enumerate services: ${error.message}")
        }
    }

    /** Clears Android's cached GATT services (hidden API, same effect as ble-plx's `refreshGatt: OnConnected`). */
    private fun refreshGattCache(gatt: BluetoothGatt) {
        try {
            gatt.javaClass.getMethod("refresh").invoke(gatt)
        } catch (_: Exception) {
        }
    }
}
