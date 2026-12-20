package com.edenwood.deepsound.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.edenwood.deepsound.protocol.RsrBleProtocol
import com.edenwood.deepsound.protocol.toHexString
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ScannedBleDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val hasRsrService: Boolean,
    val hasRsrManufacturer: Boolean,
    val manufacturerInfo: String?,
    val device: BluetoothDevice
)

enum class BleConnectionState {
    DISCONNECTED,
    CONNECTING,
    DISCOVERING,
    READY
}

data class BleLogEntry(
    val timestamp: String,
    val direction: String, // "TX", "RX", "SYS"
    val message: String
)

class BleController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _showAllDevices = MutableStateFlow(false)
    val showAllDevices: StateFlow<Boolean> = _showAllDevices.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = _scannedDevices.asStateFlow()

    private val _connectionState = MutableStateFlow(BleConnectionState.DISCONNECTED)
    val connectionState: StateFlow<BleConnectionState> = _connectionState.asStateFlow()

    private val _connectedDeviceName = MutableStateFlow<String?>(null)
    val connectedDeviceName: StateFlow<String?> = _connectedDeviceName.asStateFlow()

    private val _systemState = MutableStateFlow(RsrBleProtocol.SystemState())
    val systemState: StateFlow<RsrBleProtocol.SystemState> = _systemState.asStateFlow()

    private val _logs = MutableStateFlow<List<BleLogEntry>>(emptyList())
    val logs: StateFlow<List<BleLogEntry>> = _logs.asStateFlow()

    private val discoveredDevices = linkedMapOf<String, ScannedBleDevice>()
    private var gatt: BluetoothGatt? = null
    private var controlChar: BluetoothGattCharacteristic? = null
    private val rxAccumulator = mutableListOf<Byte>()
    private val writeQueue = Channel<ByteArray>(capacity = 64)

    init {
        scope.launch {
            for (packet in writeQueue) {
                sendPacketBlocking(packet)
                delay(90)
            }
        }
    }

    fun setShowAllDevices(showAll: Boolean) {
        _showAllDevices.value = showAll
        refreshVisibleDevices()
    }

    private fun refreshVisibleDevices() {
        val showAll = _showAllDevices.value
        val filtered = discoveredDevices.values.filter { d ->
            showAll ||
                d.hasRsrManufacturer ||
                d.hasRsrService ||
                d.name.equals(RsrBleProtocol.DEVICE_BLE_NAME, ignoreCase = true) ||
                isLikelyEdenwoodName(d.name)
        }.sortedWith(
            compareByDescending<ScannedBleDevice> { it.hasRsrManufacturer }
                .thenByDescending { it.hasRsrService }
                .thenByDescending { it.rssi }
        )
        _scannedDevices.value = filtered
    }

    private fun isLikelyEdenwoodName(name: String): Boolean {
        val u = name.uppercase(Locale.ROOT)
        return u.contains("RC-B") ||
            u.contains("SP7412") ||
            u.contains("EDENWOOD") ||
            u.contains("DEEP") ||
            u.contains("WE.BOOST") ||
            u.contains("RSR")
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            appendLog("SYS", "Adaptateur BLE indisponible ou Bluetooth desactive.")
            return
        }
        discoveredDevices.clear()
        _scannedDevices.value = emptyList()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, scanCallback)
        _isScanning.value = true
        appendLog("SYS", "Scan BLE demarre (recherche RC-B / 0x5352)...")
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        _isScanning.value = false
    }

    @SuppressLint("MissingPermission")
    fun connect(device: ScannedBleDevice) {
        stopScan()
        disconnect()
        _connectionState.value = BleConnectionState.CONNECTING
        _connectedDeviceName.value = device.name
        appendLog("SYS", "Connexion a ${device.name} (${device.address})...")
        gatt = device.device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        gatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {
            }
        }
        gatt = null
        controlChar = null
        synchronized(rxAccumulator) {
            rxAccumulator.clear()
        }
        _connectionState.value = BleConnectionState.DISCONNECTED
        _connectedDeviceName.value = null
        appendLog("SYS", "Dongle libere (disponible pour la telecommande physique).")
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun refreshStatus() = enqueueFrame(RsrBleProtocol.getStatusFrame(), "GET_STATUS (0x10)")

    fun togglePower() {
        enqueueFrame(RsrBleProtocol.powerToggleFrame(), "POWER_TOGGLE (11 03 08)")
        enqueueFrame(RsrBleProtocol.getStatusFrame(), "GET_STATUS")
    }

    fun setPower(on: Boolean) {
        if (_systemState.value.statusValid && _systemState.value.powerOn == on) {
            appendLog("SYS", "Deja ${if (on) "allume" else "en veille"}.")
            return
        }
        togglePower()
    }

    fun setSource(source: RsrBleProtocol.InputSource) {
        enqueueFrame(RsrBleProtocol.setSourceFrame(source), "SOURCE ${source.label}")
        enqueueFrame(RsrBleProtocol.getStatusFrame(), "GET_STATUS")
    }

    fun setMasterVolume(volume0to100: Int) {
        val v = volume0to100.coerceIn(0, RsrBleProtocol.VOLUME_MAX)
        enqueueFrame(RsrBleProtocol.setVolumeFrame(v), "VOLUME VOL${"%02d".format(v)}")
    }

    fun setMute(muted: Boolean) {
        enqueueFrame(RsrBleProtocol.setMuteFrame(muted), "MUTE $muted")
    }

    fun setSoundMode(mode: RsrBleProtocol.SoundMode) {
        enqueueFrame(RsrBleProtocol.setSoundModeFrame(mode), "MODE ${mode.label}")
        enqueueFrame(RsrBleProtocol.getStatusFrame(), "GET_STATUS")
    }

    fun setBass(level: Int) {
        val clamped = level.coerceIn(RsrBleProtocol.MIN_CH_VOL_DB, RsrBleProtocol.MAX_CH_VOL_DB)
        enqueueFrame(RsrBleProtocol.setBassFrame(clamped), "BASS $clamped")
    }

    fun setSurround(level: Int) {
        val clamped = level.coerceIn(RsrBleProtocol.MIN_CH_VOL_DB, RsrBleProtocol.MAX_CH_VOL_DB)
        enqueueFrame(RsrBleProtocol.setSurroundFrame(clamped), "SURROUND $clamped")
    }

    fun setChannelVolumeDb(channel: RsrBleProtocol.SpeakerChannel, db: Int) {
        val clamped = db.coerceIn(RsrBleProtocol.MIN_CH_VOL_DB, RsrBleProtocol.MAX_CH_VOL_DB)
        _systemState.value = _systemState.value.copy(
            channelVolumesDb = _systemState.value.channelVolumesDb + (channel to clamped)
        )
        enqueueFrame(
            RsrBleProtocol.setChannelVolDbFrame(channel, clamped),
            "CH_VOL ch${channel.index}(${channel.shortLabel})=$clamped"
        )
    }

    fun setChannelDistanceMeters(channel: RsrBleProtocol.SpeakerChannel, meters: Float) {
        val clamped = meters.coerceIn(RsrBleProtocol.MIN_DIST_M, RsrBleProtocol.MAX_DIST_M)
        _systemState.value = _systemState.value.copy(
            channelDistancesM = _systemState.value.channelDistancesM + (channel to clamped)
        )
        enqueueFrame(
            RsrBleProtocol.setChannelDistanceMetersFrame(channel, clamped),
            "CH_DIST ch${channel.index}(${channel.shortLabel})=${"%.1f".format(clamped)}m"
        )
    }

    fun sendStructuredCommand(cmd: Int, payload: ByteArray) =
        enqueueFrame(RsrBleProtocol.buildFrame(cmd, payload), "CMD 0x%02X".format(cmd))

    fun sendRawHex(hex: String) {
        val bytes = RsrBleProtocol.parseHexString(hex)
        enqueueFrame(bytes, "RAW")
    }

    private fun enqueueFrame(frame: ByteArray, label: String) {
        if (_connectionState.value != BleConnectionState.READY || controlChar == null) {
            appendLog("SYS", "Non connecte : trame ignoree ($label -> ${frame.toHexString()})")
            return
        }
        appendLog("TX", "$label | ${frame.toHexString()}")
        writeQueue.trySend(frame)
    }

    @SuppressLint("MissingPermission")
    private fun sendPacketBlocking(packet: ByteArray) {
        val g = gatt ?: return
        val ch = controlChar ?: return
        val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(ch, packet, writeType)
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = writeType
            @Suppress("DEPRECATION")
            ch.value = packet
            @Suppress("DEPRECATION")
            g.writeCharacteristic(ch)
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = result.scanRecord?.deviceName ?: dev.name ?: "Appareil inconnu"
            val uuids = result.scanRecord?.serviceUuids.orEmpty()
            val hasRsrService = uuids.contains(ParcelUuid(RsrBleProtocol.SERVICE_UUID))
            val mfrBytes = result.scanRecord?.getManufacturerSpecificData(RsrBleProtocol.MANUFACTURER_ID)
            val hasRsrMfr = mfrBytes != null
            val mfrInfo = mfrBytes?.let { b ->
                val ascii = b.map { c ->
                    val v = c.toInt() and 0xFF
                    if (v in 32..126) v.toChar() else '.'
                }.joinToString("")
                "RS/0x5352: $ascii (${b.toHexString()})"
            }
            discoveredDevices[dev.address] = ScannedBleDevice(
                address = dev.address,
                name = name,
                rssi = result.rssi,
                hasRsrService = hasRsrService,
                hasRsrManufacturer = hasRsrMfr,
                manufacturerInfo = mfrInfo,
                device = dev
            )
            refreshVisibleDevices()
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            appendLog("SYS", "Echec scan BLE (code=$errorCode)")
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                _connectionState.value = BleConnectionState.DISCOVERING
                appendLog("SYS", "Connecte. Decouverte des services GATT...")
                gatt.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                _connectionState.value = BleConnectionState.DISCONNECTED
                controlChar = null
                appendLog("SYS", "Deconnecte (status=$status).")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                appendLog("SYS", "Erreur decouverte services ($status)")
                return
            }
            val service = gatt.getService(RsrBleProtocol.SERVICE_UUID)
            val char = service?.getCharacteristic(RsrBleProtocol.CHAR_UUID)
            if (char == null) {
                val found = gatt.services.joinToString { it.uuid.toString().take(8) }
                appendLog("SYS", "Service RSR introuvable ! Services presents: $found")
                return
            }
            controlChar = char
            gatt.setCharacteristicNotification(char, true)
            val cccd = char.getDescriptor(RsrBleProtocol.CCCD_UUID)
            if (cccd != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    @Suppress("DEPRECATION")
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(cccd)
                }
            }
            _connectionState.value = BleConnectionState.READY
            appendLog("SYS", "Canal RC-B BLE pret (attente trame 0x40 auto...)")
            scope.launch {
                delay(1500)
                if (_connectionState.value == BleConnectionState.READY && !_systemState.value.statusValid) {
                    refreshStatus()
                }
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            handleIncomingBytes(characteristic.value ?: return)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleIncomingBytes(value)
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray) {
        appendLog("RX", bytes.toHexString())
        synchronized(rxAccumulator) {
            for (b in bytes) rxAccumulator.add(b)
            if (rxAccumulator.size > 1024) rxAccumulator.clear()
            val (frames, consumed) = RsrBleProtocol.parseFramesWithRemainder(rxAccumulator.toByteArray())
            if (consumed > 0) {
                repeat(consumed) { rxAccumulator.removeAt(0) }
            }
            if (frames.isNotEmpty()) {
                var nextState = _systemState.value
                for (f in frames) {
                    nextState = RsrBleProtocol.applyNotification(nextState, f)
                }
                _systemState.value = nextState
            }
        }
    }

    private fun appendLog(dir: String, msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT).format(Date())
        val current = _logs.value
        val updated = (listOf(BleLogEntry(ts, dir, msg)) + current).take(200)
        _logs.value = updated
    }
}
