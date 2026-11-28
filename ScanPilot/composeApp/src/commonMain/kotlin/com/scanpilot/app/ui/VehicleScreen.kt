package com.scanpilot.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.scanpilot.app.AppController
import com.scanpilot.app.ConnState
import com.scanpilot.core.coding.WriteGuard
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.scan.ScanRange

@Composable
fun VehicleScreen(c: AppController) {
    val id by c.identity.collectAsState()
    val conn by c.conn.collectAsState()
    val profile by c.activeProfile.collectAsState()
    val profiles by c.profiles.collectAsState()
    val found by c.foundModules.collectAsState()
    var profileMenu by remember { mutableStateOf(false) }
    var openModule by remember { mutableStateOf<ModuleDef?>(null) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            SectionCard("Vehicle", action = { TextButton(onClick = { c.refreshIdentity() }) { Text("Refresh") } }) {
                KeyValue("VIN", id?.vin ?: "not reported")
                (conn as? ConnState.Connected)?.let {
                    KeyValue("Protocol", it.adapter.protocol.label)
                    KeyValue("Adapter", it.adapter.version)
                    it.adapter.voltage?.let { v -> KeyValue("Battery (at adapter)", v) }
                }
                id?.ecuNames?.forEach { KeyValue("ECU", it) }
                id?.calibrationIds?.forEach { KeyValue("Calibration ID", it) }
                KeyValue("Responding OBD ECUs", id?.modules?.joinToString() ?: "—")
            }
        }
        item {
            SectionCard("Profile") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(profile.name)
                        Text(profile.description, style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(onClick = { profileMenu = true }) { Text("Change") }
                    DropdownMenu(profileMenu, onDismissRequest = { profileMenu = false }) {
                        DropdownMenuItem(text = { Text("Automatic (by VIN)") }, onClick = { c.chooseProfile(null); profileMenu = false })
                        profiles.forEach { p ->
                            DropdownMenuItem(text = { Text(p.name) }, onClick = { c.chooseProfile(p.id); profileMenu = false })
                        }
                    }
                }
            }
        }
        item {
            SectionCard("Module scan") {
                Text("Finds modules by sending a read-only 'tester present' to each address. Nothing is changed.",
                    style = MaterialTheme.typography.bodySmall)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { c.scanModules(ScanRange.PROFILE) }) { Text("Known") }
                    OutlinedButton(onClick = { c.scanModules(ScanRange.CAN11) }) { Text("11-bit") }
                    OutlinedButton(onClick = { c.scanModules(ScanRange.CAN29) }) { Text("29-bit") }
                }
                Text("Full scans take 30–90 s. Honda: use 29-bit.", style = MaterialTheme.typography.labelSmall)
            }
        }
        val knownIds = found.map { it.module.target }.toSet()
        items(c.allModules().sortedBy { if (it.target in knownIds) 0 else 1 }) { m ->
            val f = found.firstOrNull { it.module.target == m.target }
            SectionCard(m.name, modifier = Modifier.clickable { openModule = m }) {
                Text("${m.target.label} · ${WriteGuard.effectiveCategory(m).label}${if (m.dialect == "kwp") " · KWP" else ""}",
                    style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                Text(if (f != null) "● Responding" else "Not checked / no response",
                    color = if (f != null) Ok else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    style = MaterialTheme.typography.labelSmall)
                f?.identification?.forEach { (k, v) -> KeyValue(k, v) }
                ConfidenceTag(m.confidence)
            }
        }
    }

    openModule?.let { m -> ModuleDialog(c, m) { openModule = null } }
}

@Composable
private fun ModuleDialog(c: AppController, m: ModuleDef, onDismiss: () -> Unit) {
    val all by c.moduleDtcs.collectAsState()
    val list = all[m.id]
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(m.name) },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(m.target.label, fontFamily = FontFamily.Monospace)
                m.notes?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { c.readModuleDtcs(m) }) { Text("Read codes") }
                    OutlinedButton(onClick = { confirm = true }, enabled = list != null) { Text("Clear codes") }
                }
                when {
                    list == null -> Text("Codes not read yet.", style = MaterialTheme.typography.bodySmall)
                    list.isEmpty() -> Text("No codes stored.", color = Ok)
                    else -> list.forEach { DtcRow(it) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
    if (confirm) ConfirmDialog(
        "Clear ${m.name} codes?",
        "Erases the fault memory of this module. Warning lamps for faults that are still present will come back. Vehicle must be stopped.",
        confirm = "Clear", danger = true, onConfirm = { c.clearModuleDtcs(m) }, onDismiss = { confirm = false },
    )
}
