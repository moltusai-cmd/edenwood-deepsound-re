package com.edenwood.deepsound

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.edenwood.deepsound.ble.BleConnectionState
import com.edenwood.deepsound.ui.screens.CalibrationScreen
import com.edenwood.deepsound.ui.screens.ChannelsScreen
import com.edenwood.deepsound.ui.screens.ConnectionScreen
import com.edenwood.deepsound.ui.screens.ConsoleScreen
import com.edenwood.deepsound.ui.screens.RemoteScreen
import com.edenwood.deepsound.ui.theme.EdenwoodTheme

private enum class AppTab(val label: String, val icon: ImageVector) {
    CONNECTION("Connexion", Icons.Default.Bluetooth),
    REMOTE("Telec.", Icons.Default.SettingsRemote),
    CHANNELS("Canaux", Icons.Default.Equalizer),
    CALIBRATION("Calibr.", Icons.Default.Mic),
    CONSOLE("Console", Icons.Default.Terminal)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            EdenwoodTheme {
                EdenwoodApp()
            }
        }
    }
}

@Composable
fun EdenwoodApp(vm: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val requiredPermissions = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
            add(Manifest.permission.RECORD_AUDIO)
        }.toTypedArray()
    }

    fun checkAllGranted(): Boolean = requiredPermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun checkMicGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    var allPermissionsGranted by remember { mutableStateOf(checkAllGranted()) }
    var micGranted by remember { mutableStateOf(checkMicGranted()) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        allPermissionsGranted = checkAllGranted()
        micGranted = checkMicGranted()
    }

    val isScanning by vm.isScanning.collectAsState()
    val showAllDevices by vm.showAllDevices.collectAsState()
    val scannedDevices by vm.scannedDevices.collectAsState()
    val connectionState by vm.connectionState.collectAsState()
    val connectedName by vm.connectedDeviceName.collectAsState()
    val systemState by vm.systemState.collectAsState()
    val bleLogs by vm.bleLogs.collectAsState()
    val calibState by vm.calibrationState.collectAsState()
    val applyProgress by vm.applyProgress.collectAsState()

    val isBleReady = connectionState == BleConnectionState.READY
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    val tabs = AppTab.entries

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { idx, tab ->
                    NavigationBarItem(
                        selected = selectedTabIndex == idx,
                        onClick = { selectedTabIndex = idx },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (tabs[selectedTabIndex]) {
                AppTab.CONNECTION -> ConnectionScreen(
                    permissionsGranted = allPermissionsGranted,
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions) },
                    isScanning = isScanning,
                    showAllDevices = showAllDevices,
                    devices = scannedDevices,
                    connectionState = connectionState,
                    connectedName = connectedName,
                    onToggleShowAll = vm::setShowAllDevices,
                    onStartScan = vm::startScan,
                    onStopScan = vm::stopScan,
                    onConnect = vm::connect,
                    onDisconnect = vm::disconnect
                )

                AppTab.REMOTE -> RemoteScreen(
                    systemState = systemState,
                    isConnected = isBleReady,
                    onRefreshStatus = vm::refreshStatus,
                    onDisconnect = vm::disconnect,
                    onTogglePower = vm::togglePower,
                    onSetVolume = vm::setMasterVolume,
                    onSetMute = vm::setMute,
                    onSetSource = vm::setSource,
                    onSetSoundMode = vm::setSoundMode,
                    onSetBass = vm::setBass,
                    onSetSurround = vm::setSurround
                )

                AppTab.CHANNELS -> ChannelsScreen(
                    systemState = systemState,
                    isConnected = isBleReady,
                    onSetVolume = vm::setChannelVolumeDb,
                    onSetDistance = vm::setChannelDistanceM,
                    onResetAll = vm::resetAllChannels
                )

                AppTab.CALIBRATION -> CalibrationScreen(
                    calibState = calibState,
                    isBleConnected = isBleReady,
                    micPermissionGranted = micGranted,
                    applyProgress = applyProgress,
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions) },
                    onSetMode = vm::setCalibrationMode,
                    onSetBaseDistance = vm::setBaseDistance,
                    onToggleChannel = vm::toggleCalibChannel,
                    onMeasureAmbient = vm::measureAmbient,
                    onMeasureChannel = vm::measureSingleChannel,
                    onRunFullAuto = vm::runFullAutoCalibration,
                    onApplyPlan = vm::applyCalibrationPlan,
                    onReset = vm::resetCalibration
                )

                AppTab.CONSOLE -> ConsoleScreen(
                    isConnected = isBleReady,
                    systemState = systemState,
                    logs = bleLogs,
                    onSendStructured = vm::sendStructured,
                    onSendRawHex = vm::sendRawHex,
                    onClearLogs = vm::clearLogs
                )
            }
        }
    }
}
