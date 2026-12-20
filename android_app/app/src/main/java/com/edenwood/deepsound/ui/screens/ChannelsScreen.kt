package com.edenwood.deepsound.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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

@Composable
fun ChannelsScreen(
    systemState: RsrBleProtocol.SystemState,
    isConnected: Boolean,
    onSetVolume: (RsrBleProtocol.SpeakerChannel, Int) -> Unit,
    onSetDistance: (RsrBleProtocol.SpeakerChannel, Float) -> Unit,
    onResetAll: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Niveaux & Distances",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            OutlinedButton(onClick = onResetAll, enabled = isConnected) {
                Text("Tout a 0")
            }
        }

        Text(
            text = "Commandes verifiees 0x14 <ch 1..6> <val+5> et 0x15 <ch 1..6> <dm>. Le canal 4 pilote aussi SAT VOL.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        RsrBleProtocol.SpeakerChannel.entries.forEach { ch ->
            val currentVol = systemState.channelVolumesDb[ch] ?: 0
            val currentDist = systemState.channelDistancesM[ch] ?: 0.0f

            var volUi by remember(currentVol) { mutableFloatStateOf(currentVol.toFloat()) }
            var distUi by remember(currentDist) { mutableFloatStateOf(currentDist) }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(ch.frenchLabel, fontWeight = FontWeight.Bold)
                    Text(
                        "Gain : ${if (volUi.roundToInt() > 0) "+" else ""}${volUi.roundToInt()}  (0x14 0x0${ch.index} -> ${volUi.roundToInt() + RsrBleProtocol.LEVEL_OFFSET})",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = volUi,
                        onValueChange = { volUi = it },
                        onValueChangeFinished = { onSetVolume(ch, volUi.roundToInt()) },
                        valueRange = RsrBleProtocol.MIN_CH_VOL_DB.toFloat()..RsrBleProtocol.MAX_CH_VOL_DB.toFloat(),
                        steps = 9,
                        enabled = isConnected
                    )

                    Text(
                        "Distance : ${"%.1f".format(distUi)} m  (0x15 0x0${ch.index})",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = distUi,
                        onValueChange = { distUi = (it * 10f).roundToInt() / 10f },
                        onValueChangeFinished = { onSetDistance(ch, distUi) },
                        valueRange = RsrBleProtocol.MIN_DIST_M..RsrBleProtocol.MAX_DIST_M,
                        enabled = isConnected
                    )
                }
            }
        }
    }
}
