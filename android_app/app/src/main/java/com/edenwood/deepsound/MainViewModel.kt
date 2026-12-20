package com.edenwood.deepsound

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.edenwood.deepsound.ble.BleConnectionState
import com.edenwood.deepsound.ble.BleController
import com.edenwood.deepsound.ble.BleLogEntry
import com.edenwood.deepsound.ble.ScannedBleDevice
import com.edenwood.deepsound.calibration.CalibrationEngine
import com.edenwood.deepsound.calibration.CalibrationSourceMode
import com.edenwood.deepsound.calibration.CalibrationUiState
import com.edenwood.deepsound.protocol.RsrBleProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    val bleController = BleController(application.applicationContext)
    val calibrationEngine = CalibrationEngine()

    val isScanning: StateFlow<Boolean> = bleController.isScanning
    val showAllDevices: StateFlow<Boolean> = bleController.showAllDevices
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = bleController.scannedDevices
    val connectionState: StateFlow<BleConnectionState> = bleController.connectionState
    val connectedDeviceName: StateFlow<String?> = bleController.connectedDeviceName
    val systemState: StateFlow<RsrBleProtocol.SystemState> = bleController.systemState
    val bleLogs: StateFlow<List<BleLogEntry>> = bleController.logs
    val calibrationState: StateFlow<CalibrationUiState> = calibrationEngine.state

    private val _applyProgress = MutableStateFlow<String?>(null)
    val applyProgress: StateFlow<String?> = _applyProgress.asStateFlow()

    fun startScan() = bleController.startScan()
    fun stopScan() = bleController.stopScan()
    fun setShowAllDevices(showAll: Boolean) = bleController.setShowAllDevices(showAll)
    fun connect(device: ScannedBleDevice) = bleController.connect(device)
    fun disconnect() = bleController.disconnect()
    fun clearLogs() = bleController.clearLogs()

    fun refreshStatus() = bleController.refreshStatus()
    fun togglePower() = bleController.togglePower()
    fun setMasterVolume(vol0to100: Int) = bleController.setMasterVolume(vol0to100)
    fun setMute(muted: Boolean) = bleController.setMute(muted)
    fun setSource(src: RsrBleProtocol.InputSource) = bleController.setSource(src)
    fun setSoundMode(mode: RsrBleProtocol.SoundMode) = bleController.setSoundMode(mode)
    fun setBass(level: Int) = bleController.setBass(level)
    fun setSurround(level: Int) = bleController.setSurround(level)
    fun setChannelVolumeDb(ch: RsrBleProtocol.SpeakerChannel, db: Int) =
        bleController.setChannelVolumeDb(ch, db)
    fun setChannelDistanceM(ch: RsrBleProtocol.SpeakerChannel, m: Float) =
        bleController.setChannelDistanceMeters(ch, m)

    fun resetAllChannels() {
        viewModelScope.launch {
            for (ch in RsrBleProtocol.SpeakerChannel.entries) {
                bleController.setChannelVolumeDb(ch, 0)
                delay(100)
                bleController.setChannelDistanceMeters(ch, 0.0f)
                delay(100)
            }
            bleController.refreshStatus()
        }
    }

    fun sendStructured(cmd: Int, payload: ByteArray) = bleController.sendStructuredCommand(cmd, payload)
    fun sendRawHex(hex: String) = bleController.sendRawHex(hex)

    // --- Calibration ---
    fun setCalibrationMode(mode: CalibrationSourceMode) = calibrationEngine.setMode(mode)
    fun setBaseDistance(meters: Float) = calibrationEngine.setBaseDistanceMeters(meters)
    fun toggleCalibChannel(ch: RsrBleProtocol.SpeakerChannel) = calibrationEngine.toggleChannelSelection(ch)
    fun resetCalibration() = calibrationEngine.resetMeasurements()

    fun measureAmbient() {
        viewModelScope.launch {
            calibrationEngine.measureAmbientNoise()
        }
    }

    fun measureSingleChannel(ch: RsrBleProtocol.SpeakerChannel) {
        viewModelScope.launch {
            calibrationEngine.measureChannel(ch)
        }
    }

    fun runFullAutoCalibration() {
        viewModelScope.launch {
            val amb = calibrationEngine.measureAmbientNoise()
            if (amb == null) return@launch
            delay(350)
            val targets = calibrationState.value.selectedChannels.sortedBy { it.index }
            for (ch in targets) {
                calibrationEngine.measureChannel(ch)
                delay(400)
            }
        }
    }

    fun applyCalibrationPlan() {
        val plan = calibrationState.value.plan ?: return
        viewModelScope.launch {
            _applyProgress.value = "Envoi des gains et distances BLE..."
            for (s in plan.suggestions) {
                bleController.setChannelVolumeDb(s.channel, s.recommendedGainDb)
                delay(110)
                bleController.setChannelDistanceMeters(s.channel, s.recommendedDistanceM)
                delay(110)
            }
            bleController.refreshStatus()
            _applyProgress.value = "Calibration appliquee (${plan.suggestions.size} canaux)."
            delay(2500)
            _applyProgress.value = null
        }
    }

    override fun onCleared() {
        super.onCleared()
        bleController.disconnect()
    }
}
