package com.edenwood.deepsound.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.edenwood.deepsound.protocol.RsrBleProtocol
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RemoteScreen(
    systemState: RsrBleProtocol.SystemState,
    isConnected: Boolean,
    onRefreshStatus: () -> Unit,
    onDisconnect: () -> Unit,
    onTogglePower: () -> Unit,
    onSetVolume: (Int) -> Unit,
    onSetMute: (Boolean) -> Unit,
    onSetSource: (RsrBleProtocol.InputSource) -> Unit,
    onSetSoundMode: (RsrBleProtocol.SoundMode) -> Unit,
    onSetBass: (Int) -> Unit,
    onSetSurround: (Int) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Telecommande & DSP",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Etat du dongle RC-B", fontWeight = FontWeight.SemiBold)
                val powerLabel = if (!systemState.statusValid) "En attente du statut..." else if (systemState.powerOn) "Allume" else "Veille"
                Text("Alimentation : $powerLabel  |  Source : ${if (systemState.powerOn) systemState.source.label else "Standby"}")
                Text("Volume : VOL${"%02d".format(systemState.masterVolume)}  |  Muet : ${if (systemState.muted) "OUI" else "Non"}")
                Text("Audio BT connecte : ${if (systemState.btAudioConnected) "Oui" else "Non"}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onTogglePower, enabled = isConnected) {
                        Text(if (systemState.powerOn) "Mettre en veille" else "Allumer")
                    }
                    OutlinedButton(onClick = onRefreshStatus, enabled = isConnected) {
                        Text("Rafraichir (0x10)")
                    }
                    OutlinedButton(onClick = onDisconnect, enabled = isConnected) {
                        Text("Liberer BLE")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Volume principal (0..100, pas de 2)", fontWeight = FontWeight.SemiBold)
                var volSlider by remember(systemState.masterVolume) {
                    mutableFloatStateOf(systemState.masterVolume.toFloat())
                }
                val snappedVol = ((volSlider / 2f).roundToInt() * 2).coerceIn(0, 100)
                Text("VOL${"%02d".format(snappedVol)}")
                Slider(
                    value = volSlider,
                    onValueChange = { volSlider = it },
                    onValueChangeFinished = { onSetVolume(snappedVol) },
                    valueRange = 0f..100f,
                    steps = 49,
                    enabled = isConnected && systemState.powerOn
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onSetVolume((systemState.masterVolume - 2).coerceAtLeast(0)) },
                            enabled = isConnected && systemState.powerOn
                        ) { Text("-2") }
                        OutlinedButton(
                            onClick = { onSetVolume((systemState.masterVolume + 2).coerceAtMost(100)) },
                            enabled = isConnected && systemState.powerOn
                        ) { Text("+2") }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Muet")
                        Switch(
                            checked = systemState.muted,
                            onCheckedChange = onSetMute,
                            enabled = isConnected
                        )
                    }
                }
                if (isConnected && systemState.statusValid && !systemState.powerOn) {
                    Text(
                        "Note : le dongle ignore volume et source lorsqu'il est en veille.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Source audio", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RsrBleProtocol.InputSource.entries.forEach { src ->
                        FilterChip(
                            selected = systemState.powerOn && systemState.source == src,
                            onClick = { onSetSource(src) },
                            enabled = isConnected && systemState.powerOn,
                            label = { Text(src.label) }
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Mode sonore & Reglages (-5..+5)", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RsrBleProtocol.SoundMode.entries.forEach { mode ->
                        FilterChip(
                            selected = systemState.soundMode == mode,
                            onClick = { onSetSoundMode(mode) },
                            enabled = isConnected,
                            label = { Text(mode.label) }
                        )
                    }
                }

                var bassSlider by remember(systemState.bassDb) { mutableFloatStateOf(systemState.bassDb.toFloat()) }
                val bassInt = bassSlider.roundToInt()
                Text("Basses (BASS) : ${if (bassInt > 0) "+" else ""}$bassInt")
                Slider(
                    value = bassSlider,
                    onValueChange = { bassSlider = it },
                    onValueChangeFinished = { onSetBass(bassSlider.roundToInt()) },
                    valueRange = RsrBleProtocol.MIN_CH_VOL_DB.toFloat()..RsrBleProtocol.MAX_CH_VOL_DB.toFloat(),
                    steps = 9,
                    enabled = isConnected
                )

                var surrSlider by remember(systemState.surroundDb) { mutableFloatStateOf(systemState.surroundDb.toFloat()) }
                val surrInt = surrSlider.roundToInt()
                Text("Surround (SAT VOL) : ${if (surrInt > 0) "+" else ""}$surrInt")
                Slider(
                    value = surrSlider,
                    onValueChange = { surrSlider = it },
                    onValueChangeFinished = { onSetSurround(surrSlider.roundToInt()) },
                    valueRange = RsrBleProtocol.MIN_CH_VOL_DB.toFloat()..RsrBleProtocol.MAX_CH_VOL_DB.toFloat(),
                    steps = 9,
                    enabled = isConnected
                )
            }
        }
    }
}
