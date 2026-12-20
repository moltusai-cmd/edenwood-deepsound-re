package com.edenwood.deepsound.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.edenwood.deepsound.ble.BleLogEntry
import com.edenwood.deepsound.protocol.RsrBleProtocol
import com.edenwood.deepsound.protocol.toHexString

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConsoleScreen(
    isConnected: Boolean,
    systemState: RsrBleProtocol.SystemState,
    logs: List<BleLogEntry>,
    onSendStructured: (Int, ByteArray) -> Unit,
    onSendRawHex: (String) -> Unit,
    onClearLogs: () -> Unit
) {
    var cmdHex by remember { mutableStateOf("10") }
    var payloadHex by remember { mutableStateOf("") }
    var rawHex by remember { mutableStateOf("5A 02 10 6C") }
    var parseError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Console BLE GATT (RC-B)",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Statut brut 0x40 (25 octets)${if (systemState.statusValid) "" else " — en attente"} :",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    systemState.rawStatusPayload.toHexString(),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Trames verifiees RC-B :", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onSendStructured(RsrBleProtocol.CMD_GET_STATUS, byteArrayOf()) }, enabled = isConnected) {
                        Text("0x10 STATUS")
                    }
                    OutlinedButton(onClick = { onSendStructured(RsrBleProtocol.CMD_KEY, byteArrayOf(0x03, 0x08)) }, enabled = isConnected) {
                        Text("0x11 POWER")
                    }
                    OutlinedButton(onClick = { onSendStructured(RsrBleProtocol.CMD_SET_CH_VOL, byteArrayOf(4, 5)) }, enabled = isConnected) {
                        Text("0x14 CH4=0")
                    }
                    OutlinedButton(onClick = { onSendStructured(RsrBleProtocol.CMD_SET_CH_DISTANCE, byteArrayOf(4, 0)) }, enabled = isConnected) {
                        Text("0x15 CH4=0")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = cmdHex,
                        onValueChange = { cmdHex = it },
                        label = { Text("CMD hex") },
                        singleLine = true,
                        modifier = Modifier.weight(0.35f)
                    )
                    OutlinedTextField(
                        value = payloadHex,
                        onValueChange = { payloadHex = it },
                        label = { Text("Payload hex (ex: 04 05)") },
                        singleLine = true,
                        modifier = Modifier.weight(0.65f)
                    )
                }

                Button(
                    onClick = {
                        try {
                            parseError = null
                            val cmd = cmdHex.trim().removePrefix("0x").toInt(16)
                            val payload = if (payloadHex.isBlank()) byteArrayOf() else RsrBleProtocol.parseHexString(payloadHex)
                            onSendStructured(cmd, payload)
                        } catch (e: Exception) {
                            parseError = e.message
                        }
                    },
                    enabled = isConnected
                ) {
                    Text("Envoyer trame [0x5A LEN CMD ... SUM]")
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = rawHex,
                        onValueChange = { rawHex = it },
                        label = { Text("Trame brute hex") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            try {
                                parseError = null
                                onSendRawHex(rawHex)
                            } catch (e: Exception) {
                                parseError = e.message
                            }
                        },
                        enabled = isConnected
                    ) { Text("RAW") }
                }

                parseError?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Journal RX/TX (${logs.size})", fontWeight = FontWeight.SemiBold)
            OutlinedButton(onClick = onClearLogs) { Text("Effacer") }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(logs) { entry ->
                Text(
                    text = "[${entry.timestamp}] ${entry.direction}: ${entry.message}",
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = when (entry.direction) {
                        "TX" -> MaterialTheme.colorScheme.primary
                        "RX" -> MaterialTheme.colorScheme.secondary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}
