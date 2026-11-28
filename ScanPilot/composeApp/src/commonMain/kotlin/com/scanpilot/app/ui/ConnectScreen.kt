package com.scanpilot.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.scanpilot.app.AppController
import com.scanpilot.app.ConnState
import com.scanpilot.app.DeviceKind
import com.scanpilot.core.elm.ElmProtocol

@Composable
fun ConnectScreen(c: AppController, onDone: () -> Unit) {
    val conn by c.conn.collectAsState()
    val devices by c.devices.collectAsState()
    val settings by c.settings.collectAsState()
    var protoMenu by remember { mutableStateOf(false) }
    var host by remember { mutableStateOf(settings.wifiHost) }
    var port by remember { mutableStateOf(settings.wifiPort.toString()) }

    LaunchedEffect(Unit) { c.refreshDevices() }
    var sawConnecting by remember { mutableStateOf(false) }
    LaunchedEffect(conn) {
        if (conn is ConnState.Connecting) sawConnecting = true
        if (conn is ConnState.Connected && sawConnecting) { sawConnecting = false; onDone() }
    }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        item {
            when (val s = conn) {
                is ConnState.Connected -> SectionCard("Connected") {
                    KeyValue("Adapter", s.adapter.version)
                    KeyValue("Protocol", s.adapter.protocol.label)
                    s.adapter.voltage?.let { KeyValue("Battery", it) }
                    if (!s.adapter.supportsCea) Text(
                        "This adapter doesn't support CAN extended addressing (AT CEA). Toyota body ECUs won't be reachable.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onDone) { Text("Done") }
                        OutlinedButton(onClick = { c.disconnect() }) { Text("Disconnect") }
                    }
                }
                is ConnState.Connecting -> SectionCard("Connecting") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.padding(end = 12.dp))
                        Text(s.step)
                    }
                }
                is ConnState.Failed -> SectionCard("Connection failed") {
                    Text(s.reason, color = Danger)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Checklist: ignition ON (engine running not required) · adapter paired in phone Bluetooth settings (PIN usually 1234 or 0000) · " +
                            "close other OBD apps · try a fixed protocol below (2016 Honda Accord: 6 – CAN 11-bit 500k).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                ConnState.Disconnected -> SectionCard("Get started") {
                    Text("Plug the ELM327 into the OBD port under the dash, switch the ignition ON, then pick your adapter. " +
                        "Bluetooth adapters must be paired in system settings first.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item {
            SectionCard("Protocol") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(settings.protocol.label, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { protoMenu = true }) { Text("Change") }
                    DropdownMenu(expanded = protoMenu, onDismissRequest = { protoMenu = false }) {
                        ElmProtocol.entries.filter { it != ElmProtocol.UNKNOWN && it != ElmProtocol.USER1 && it != ElmProtocol.USER2 }.forEach { p ->
                            DropdownMenuItem(text = { Text("${p.code} – ${p.label}") }, onClick = {
                                c.updateSettings { it.copy(protocol = p) }; protoMenu = false
                            })
                        }
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Adapters", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { c.refreshDevices() }) { Text("Refresh") }
            }
        }
        items(devices) { d ->
            SectionCard(d.name, modifier = Modifier.clickable(enabled = conn !is ConnState.Connecting) {
                if (d.kind == DeviceKind.WIFI) c.updateSettings { it.copy(wifiHost = host.trim(), wifiPort = port.toIntOrNull() ?: 35000) }
                c.connect(d)
            }) {
                Text(
                    when (d.kind) {
                        DeviceKind.BLUETOOTH -> "Bluetooth · ${d.detail}"
                        DeviceKind.SERIAL -> "Serial port · ${d.detail}"
                        DeviceKind.WIFI -> "Wi-Fi · ${d.detail}"
                        DeviceKind.DEMO -> "Simulated vehicle — try every feature safely"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                if (d.kind == DeviceKind.WIFI) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedTextField(host, { host = it }, label = { Text("Host") }, singleLine = true, modifier = Modifier.weight(2f))
                        OutlinedTextField(port, { port = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
                if (d.id == settings.lastDeviceId) Text("Last used", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
            }
        }
        if (devices.none { it.kind == DeviceKind.BLUETOOTH || it.kind == DeviceKind.SERIAL }) item {
            Text(
                if (c.platform.isMobile) "No paired Bluetooth adapters found. Pair the ELM327 in Android Settings → Bluetooth (it usually shows as OBDII, V-LINK or similar), then tap Refresh."
                else "No COM ports found. Pair the adapter in Windows Bluetooth settings; it then appears as an outgoing COM port.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(8.dp),
            )
        }
    }
}
