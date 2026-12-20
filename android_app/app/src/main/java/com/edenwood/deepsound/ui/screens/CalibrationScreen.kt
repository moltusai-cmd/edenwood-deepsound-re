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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.edenwood.deepsound.calibration.CalibrationSourceMode
import com.edenwood.deepsound.calibration.CalibrationUiState
import com.edenwood.deepsound.protocol.RsrBleProtocol
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalibrationScreen(
    calibState: CalibrationUiState,
    isBleConnected: Boolean,
    micPermissionGranted: Boolean,
    applyProgress: String?,
    onRequestPermissions: () -> Unit,
    onSetMode: (CalibrationSourceMode) -> Unit,
    onSetBaseDistance: (Float) -> Unit,
    onToggleChannel: (RsrBleProtocol.SpeakerChannel) -> Unit,
    onMeasureAmbient: () -> Unit,
    onMeasureChannel: (RsrBleProtocol.SpeakerChannel) -> Unit,
    onRunFullAuto: () -> Unit,
    onApplyPlan: () -> Unit,
    onReset: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Auto-Calibration Micro",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        if (!micPermissionGranted) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("La permission Microphone est requise pour mesurer les niveaux SPL et retards.")
                    Button(onClick = onRequestPermissions) { Text("Autoriser Microphone") }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(calibState.statusMessage, fontWeight = FontWeight.SemiBold)
                val vuProgress = ((calibState.liveLevelDbfs + 80.0) / 80.0).toFloat().coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { vuProgress }, modifier = Modifier.fillMaxWidth())
                Text(
                    "Niveau micro : ${"%.1f".format(calibState.liveLevelDbfs)} dBFS" +
                        (calibState.ambientNoiseDbfs?.let { "  |  Ambiant : ${"%.1f".format(it)} dBFS" } ?: ""),
                    style = MaterialTheme.typography.bodySmall
                )
                calibState.lastError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                applyProgress?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Configuration de la mesure", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CalibrationSourceMode.entries.forEach { m ->
                        FilterChip(
                            selected = calibState.mode == m,
                            onClick = { onSetMode(m) },
                            enabled = !calibState.isBusy,
                            label = { Text(m.label) }
                        )
                    }
                }
                Text(calibState.mode.description, style = MaterialTheme.typography.bodySmall)

                Text("Distance de reference (Avant Gauche FL) : ${"%.1f".format(calibState.baseDistanceMeters)} m")
                Slider(
                    value = calibState.baseDistanceMeters,
                    onValueChange = { onSetBaseDistance(((it * 10f).roundToInt()) / 10f) },
                    valueRange = 0.8f..6.0f,
                    enabled = !calibState.isBusy
                )

                Text("Canaux a calibrer (gains bornes -5..+5) :", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RsrBleProtocol.SpeakerChannel.entries.forEach { ch ->
                        FilterChip(
                            selected = calibState.selectedChannels.contains(ch),
                            onClick = { onToggleChannel(ch) },
                            enabled = !calibState.isBusy,
                            label = { Text(ch.shortLabel) }
                        )
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("2. Acquisition acoustique", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onMeasureAmbient,
                        enabled = micPermissionGranted && !calibState.isBusy
                    ) { Text("Bruit ambiant") }

                    Button(
                        onClick = onRunFullAuto,
                        enabled = micPermissionGranted && !calibState.isBusy
                    ) { Text("Tout mesurer (Auto)") }

                    OutlinedButton(onClick = onReset, enabled = !calibState.isBusy) {
                        Text("RAZ")
                    }
                }

                Text(
                    "Mesure canal par canal (utile en mode Guide 5.1 ou pour refaire un canal) :",
                    style = MaterialTheme.typography.bodySmall
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    calibState.selectedChannels.sortedBy { it.index }.forEach { ch ->
                        val measured = calibState.measurements[ch]
                        OutlinedButton(
                            onClick = { onMeasureChannel(ch) },
                            enabled = micPermissionGranted && !calibState.isBusy
                        ) {
                            val badge = if (measured != null) " (${"%.1f".format(measured.levelDbfs)})" else ""
                            Text("${ch.shortLabel}$badge")
                        }
                    }
                }
            }
        }

        calibState.plan?.let { plan ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("3. Resultats & Corrections", fontWeight = FontWeight.Bold)
                    Text(
                        "Cible : ${"%.1f".format(plan.targetLevelDbfs)} dBFS  |  Ref temps : ${plan.referenceChannel.shortLabel} (${"%.1f".format(plan.baseDistanceMeters)} m)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    plan.suggestions.forEach { s ->
                        val sign = if (s.recommendedGainDb > 0) "+" else ""
                        val dtText = s.deltaMsFromRef?.let { " | Δt=${"%+.1f".format(it)} ms" } ?: ""
                        val warn = if (s.lowSnrWarning) " [SNR faible]" else ""
                        Text(
                            "${s.channel.shortLabel} : ${"%.1f".format(s.measuredDbfs)} dBFS -> " +
                                "Gain ${sign}${s.recommendedGainDb} | Dist ${"%.1f".format(s.recommendedDistanceM)} m" +
                                "$dtText$warn",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (s.lowSnrWarning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Button(
                        onClick = onApplyPlan,
                        enabled = isBleConnected && !calibState.isBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (isBleConnected) "Appliquer au Home Cinema (BLE)"
                            else "Connecte le dongle RC-B pour appliquer"
                        )
                    }
                }
            }
        }
    }
}
