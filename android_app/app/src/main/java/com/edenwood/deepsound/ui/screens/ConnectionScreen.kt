package com.edenwood.deepsound.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.edenwood.deepsound.ble.BleConnectionState
import com.edenwood.deepsound.ble.ScannedBleDevice

@Composable
fun ConnectionScreen(
    permissionsGranted: Boolean,
    onRequestPermissions: () -> Unit,
    isScanning: Boolean,
    showAllDevices: Boolean,
    devices: List<ScannedBleDevice>,
    connectionState: BleConnectionState,
    connectedName: String?,
    onToggleShowAll: (Boolean) -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (ScannedBleDevice) -> Unit,
    onDisconnect: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Connexion BLE — Dongle RC-B",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val statusTxt = when (connectionState) {
                    BleConnectionState.DISCONNECTED -> "Deconnecte"
                    BleConnectionState.CONNECTING -> "Connexion en cours..."
                    BleConnectionState.DISCOVERING -> "Decouverte des services GATT..."
                    BleConnectionState.READY -> "Connecte : ${connectedName ?: "RC-B"}"
                }
                Text("Etat : $statusTxt", fontWeight = FontWeight.SemiBold)
                Text(
                    "Le dongle s'appelle RC-B et n'accepte qu'une connexion BLE a la fois : attends que l'ecran de la telecommande physique s'eteigne avant de scanner.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (connectionState != BleConnectionState.DISCONNECTED) {
                    Button(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                        Text("Liberer (Deconnecter pour la telecommande)")
                    }
                }
            }
        }

        if (!permissionsGranted) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Permissions requises : Bluetooth (scan/connexion) et Microphone (auto-calibration acoustique).",
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Button(onClick = onRequestPermissions) {
                        Text("Autoriser Bluetooth & Micro")
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Button(
                onClick = { if (isScanning) onStopScan() else onStartScan() },
                enabled = permissionsGranted
            ) {
                Text(if (isScanning) "Arreter le scan" else "Scanner RC-B")
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Tout afficher", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                Switch(checked = showAllDevices, onCheckedChange = onToggleShowAll)
            }
        }

        if (devices.isEmpty()) {
            Text(
                text = if (isScanning) {
                    "Recherche de RC-B (RS / 0x5352)... Verifie que l'ecran de la telecommande physique est eteint."
                } else {
                    "Aucun appareil detecte pour l'instant. Lance un scan."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(devices, key = { it.address }) { dev ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dev.name, fontWeight = FontWeight.Bold)
                                Text(
                                    "${dev.address}  •  ${dev.rssi} dBm",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (dev.hasRsrManufacturer) {
                                    Spacer(Modifier.height(4.dp))
                                    AssistChip(onClick = {}, label = { Text("Dongle RC-B (RS / 0x5352)") })
                                    dev.manufacturerInfo?.let {
                                        Text(
                                            it,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                } else if (dev.hasRsrService) {
                                    Spacer(Modifier.height(4.dp))
                                    AssistChip(onClick = {}, label = { Text("UUID RSR detecte") })
                                }
                            }
                            OutlinedButton(
                                onClick = { onConnect(dev) },
                                enabled = permissionsGranted
                            ) {
                                Text("Connecter")
                            }
                        }
                    }
                }
            }
        }
    }
}
