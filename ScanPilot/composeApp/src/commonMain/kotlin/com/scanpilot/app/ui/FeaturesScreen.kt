package com.scanpilot.app.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.scanpilot.app.AppController
import com.scanpilot.core.coding.CodingBackup
import com.scanpilot.core.profile.CodingFeature
import com.scanpilot.core.profile.CodingOption
import com.scanpilot.core.profile.VehicleAction
import com.scanpilot.core.profile.VehicleProfile
import com.scanpilot.core.util.Hex

private sealed class Pending {
    class Write(val p: VehicleProfile, val f: CodingFeature, val o: CodingOption) : Pending()
    class Run(val p: VehicleProfile, val a: VehicleAction) : Pending()
    class Restore(val b: CodingBackup) : Pending()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FeaturesScreen(c: AppController) {
    val profile by c.activeProfile.collectAsState()
    val user by c.userProfile.collectAsState()
    val values by c.featureValues.collectAsState()
    val backups by c.backups.collectAsState()
    val settings by c.settings.collectAsState()
    var pending by remember { mutableStateOf<Pending?>(null) }
    var notesOpen by remember { mutableStateOf(true) }

    val sources = listOf(profile, user)
    val features = sources.flatMap { p -> p.features.map { p to it } }
    val actions = sources.flatMap { p -> p.actions.map { p to it } }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            SectionCard("Safety", modifier = Modifier.padding(top = 6.dp)) {
                Text(
                    "Changes are only ever sent to body, comfort and cluster modules — never to engine, transmission, brakes, steering, " +
                        "driver-assist or airbag modules. The vehicle must be stopped (coding also needs the engine off). " +
                        "Every change is backed up first and read back to verify.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!settings.advancedMode) Text(
                    "Community/experimental items are read-only until you enable Advanced mode in Settings.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        if (profile.notes.isNotEmpty()) item {
            SectionCard("${profile.make} notes", action = { TextButton(onClick = { notesOpen = !notesOpen }) { Text(if (notesOpen) "Hide" else "Show") } }) {
                if (notesOpen) profile.notes.forEach { n ->
                    Text(n.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                    Text(n.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { Text("Coding (${features.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
        if (features.isEmpty()) item {
            Text(
                "No coding features are defined for ${profile.name} yet. Use Tools → DID Explorer to find where a setting is stored, then save it here.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp),
            )
        }
        items(features, key = { it.first.id + it.second.id }) { (p, f) ->
            val v = values[f.id]
            val writable = c.canWrite(f.confidence)
            SectionCard(f.name, action = { ConfidenceTag(f.confidence) }) {
                if (f.description.isNotBlank()) Text(f.description, style = MaterialTheme.typography.bodySmall)
                Text("${p.module(f.moduleId)?.name ?: f.moduleId} · ${f.readRequest} byte ${f.byteIndex} mask ${Hex.byte(f.mask)}" +
                    (f.source?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { c.readFeature(p, f) }) { Text("Read") }
                    Text(
                        when {
                            v == null -> "Current: not read"
                            v.option != null -> "Current: ${v.option!!.label}"
                            else -> "Current: unknown value ${Hex.byte(v.bits)}"
                        },
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    f.options.forEach { o ->
                        FilterChip(
                            selected = v?.option == o,
                            enabled = writable && v != null,
                            onClick = { pending = Pending.Write(p, f, o) },
                            label = { Text(o.label) },
                        )
                    }
                }
                if (v == null) Text("Read the current value before changing it.", style = MaterialTheme.typography.labelSmall)
            }
        }
        item { Text("Actions (${actions.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp)) }
        if (actions.isEmpty()) item {
            Text("No actions (door lock/unlock, actuator tests, service routines) are defined for ${profile.name}.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
        }
        actions.groupBy { it.second.group }.forEach { (group, list) ->
            item {
                SectionCard(group) {
                    list.forEach { (p, a) ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(a.name)
                                if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodySmall)
                                ConfidenceTag(a.confidence)
                            }
                            Button(onClick = { pending = Pending.Run(p, a) }, enabled = c.canWrite(a.confidence)) { Text("Run") }
                        }
                    }
                }
            }
        }
        item {
            SectionCard("Backups (${backups.size})") {
                if (backups.isEmpty()) Text("A backup is saved automatically before every coding change.", style = MaterialTheme.typography.bodySmall)
                backups.take(30).forEach { b ->
                    Row(Modifier.fillMaxWidth().clickable { pending = Pending.Restore(b) }.padding(vertical = 4.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(b.featureName)
                            Text("${b.moduleTx} ${b.readRequest} = ${b.original}${b.vin?.let { " · $it" } ?: ""}",
                                style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                        }
                        Text("Restore", color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }

    when (val p = pending) {
        is Pending.Write -> ConfirmDialog(
            "Change ${p.f.name}?",
            "Set to \"${p.o.label}\" in ${p.p.module(p.f.moduleId)?.name}.\n\n" +
                "Requirements: vehicle stopped, ignition ON, engine OFF. The current data is backed up first and the change is read back to verify. " +
                "You can undo it from Backups." +
                if (p.f.confidence.name == "EXPERIMENTAL" || p.f.confidence.name == "COMMUNITY") "\n\nThis is a ${p.f.confidence.label.lowercase()} definition." else "",
            confirm = "Write", onConfirm = { c.writeFeature(p.p, p.f, p.o) }, onDismiss = { pending = null },
        )
        is Pending.Run -> ConfirmDialog(
            p.a.name,
            (p.a.warning ?: p.a.description) + "\n\nVehicle must be stopped. Control is always handed back to the module afterwards.",
            confirm = "Run", onConfirm = { c.runAction(p.p, p.a) }, onDismiss = { pending = null },
        )
        is Pending.Restore -> ConfirmDialog(
            "Restore ${p.b.featureName}?",
            "Writes the saved original data (${p.b.original}) back to ${p.b.moduleTx}. Vehicle stopped, engine off.",
            confirm = "Restore", onConfirm = { c.restoreBackup(p.b) }, onDismiss = { pending = null },
        )
        null -> Unit
    }
}
