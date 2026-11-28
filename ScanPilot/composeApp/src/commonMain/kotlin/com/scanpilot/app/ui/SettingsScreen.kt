package com.scanpilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.sp
import com.scanpilot.app.AppController

@Composable
fun SettingsScreen(c: AppController, onClose: () -> Unit) {
    val s by c.settings.collectAsState()
    var confirmAdvanced by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var userText by remember { mutableStateOf(c.userDefs.text) }
    val lastExport = c.lastExport.collectAsState().value

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            Button(onClick = onClose) { Text("Done") }
        }
        SectionCard("Display") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Imperial units")
                    Text("°F, mph, psi, mpg (US). Off = metric (°C, km/h, kPa, L/100 km).", style = MaterialTheme.typography.bodySmall)
                }
                Switch(s.imperial, { v -> c.updateSettings { it.copy(imperial = v) } })
            }
        }
        SectionCard("Advanced mode") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow community / experimental definitions")
                    Text("Enables writing features and running actions that haven't been verified on a vehicle, and raw write requests in the terminal. " +
                        "The safety policy (body/comfort modules only, vehicle stopped, backups) still applies.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Switch(s.advancedMode, { v -> if (v) confirmAdvanced = true else c.updateSettings { it.copy(advancedMode = false) } })
            }
        }
        lastExport?.let { path ->
            SectionCard("Last data log") {
                Text(path, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                OutlinedButton(onClick = { c.platform.shareFile(path) }) { Text(if (c.platform.isMobile) "Share" else "Open folder") }
            }
        }
        SectionCard("Import a vehicle profile") {
            Text("Paste a profile JSON (same format as the bundled Honda/Toyota/Nissan profiles). A profile with the same id replaces the bundled one.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(importText, { importText = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 220.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            Button(onClick = { if (c.importProfile(importText)) importText = "" }, enabled = importText.isNotBlank()) { Text("Import") }
        }
        SectionCard("My definitions (JSON)") {
            Text("Your own modules, PIDs, features and actions. Applies to every vehicle. Items here are experimental.",
                style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(userText, { userText = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 360.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { c.saveUserDefinitions(userText) }) { Text("Save") }
                OutlinedButton(onClick = { userText = c.userDefs.text }) { Text("Revert") }
            }
        }
        SectionCard("About") {
            Text("ScanPilot ${AppInfo.VERSION} — ELM327 OBD2 / UDS diagnostics. Shared Kotlin Multiplatform code for Android and Windows.",
                style = MaterialTheme.typography.bodySmall)
            Text("Trouble-code descriptions are generic SAE definitions; always confirm with the manufacturer's service information.",
                style = MaterialTheme.typography.bodySmall)
        }
    }

    if (confirmAdvanced) ConfirmDialog(
        "Enable Advanced mode?",
        "Community and experimental definitions can be wrong for your exact vehicle. A wrong value in a body module can mis-set a comfort " +
            "feature until it's restored from Backups. Writes to engine, transmission, brakes, steering, driver assist and airbags stay blocked.",
        confirm = "Enable",
        onConfirm = { c.updateSettings { it.copy(advancedMode = true) } },
        onDismiss = { confirmAdvanced = false },
    )
}

object AppInfo { const val VERSION = "1.0.0" }
