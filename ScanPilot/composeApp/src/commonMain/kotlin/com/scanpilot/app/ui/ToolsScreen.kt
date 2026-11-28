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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.scanpilot.core.profile.ModuleCategory
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.scan.DidChange
import com.scanpilot.core.scan.DidExplorer
import com.scanpilot.core.util.Hex

@Composable
fun ToolsScreen(c: AppController) {
    var tab by remember { mutableStateOf(0) }
    val tabs = listOfNotNull("DID Explorer", "Terminal", "Bus monitor", if (c.isDemo) "Demo car" else null)
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = tab.coerceAtMost(tabs.size - 1)) {
            tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tabs.getOrNull(tab)) {
            "DID Explorer" -> DidExplorerTab(c)
            "Terminal" -> TerminalTab(c)
            "Bus monitor" -> MonitorTab(c)
            "Demo car" -> DemoTab(c)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DidExplorerTab(c: AppController) {
    val snaps by c.snapshots.collectAsState()
    val diff by c.diff.collectAsState()
    val found by c.foundModules.collectAsState()
    val modules = remember(found) { c.allModules().filter { it.category.writable || it.category == ModuleCategory.UNKNOWN } }
    var module by remember { mutableStateOf<ModuleDef?>(null) }
    var menu by remember { mutableStateOf(false) }
    var kwp by remember { mutableStateOf(false) }
    var extended by remember { mutableStateOf(true) }
    var preset by remember { mutableStateOf(DidExplorer.UDS_PRESETS.keys.first()) }
    var custom by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf<Pair<DidChange, Pair<Int, Int>>?>(null) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            SectionCard("How it works") {
                Text(
                    "1) Pick a body/comfort module (run Vehicle → Module scan first).  2) Take snapshot A.  " +
                        "3) Change ONE setting using the car's own settings menu.  4) Take snapshot B.  " +
                        "The identifier and bits that changed are where that setting is stored. Only read requests are sent.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        item {
            SectionCard("Setup") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(module?.let { "${it.name} (${it.target.label})" } ?: "No module selected", Modifier.weight(1f))
                    OutlinedButton(onClick = { menu = true }) { Text("Module") }
                    DropdownMenu(menu, onDismissRequest = { menu = false }) {
                        if (modules.isEmpty()) DropdownMenuItem(text = { Text("Scan for modules first") }, onClick = { menu = false })
                        modules.forEach { m ->
                            DropdownMenuItem(text = { Text("${m.name} · ${m.target.label}") }, onClick = {
                                module = m; kwp = m.dialect == "kwp"; menu = false; c.clearSnapshots()
                            })
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(kwp, { kwp = it }); Text("KWP local IDs (21xx) — Toyota/Nissan body", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(extended, { extended = it }); Text("Use extended session (some modules hide settings otherwise)", style = MaterialTheme.typography.bodySmall)
                }
                if (!kwp) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DidExplorer.UDS_PRESETS.keys.forEach { k -> FilterChip(selected = preset == k, onClick = { preset = k }, label = { Text(k, fontSize = 11.sp) }) }
                }
                if (!kwp) OutlinedTextField(custom, { custom = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Custom range, e.g. 2200-22FF (overrides preset)") })
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = module != null, onClick = {
                        module?.let { m ->
                            val ranges = if (kwp) DidExplorer.KWP_PRESET else parseRange(custom) ?: DidExplorer.UDS_PRESETS.getValue(preset)
                            c.snapshot(m, kwp, ranges, extended)
                        }
                    }) { Text("Take snapshot ${'A' + snaps.size}") }
                    OutlinedButton(onClick = { c.clearSnapshots() }) { Text("Reset") }
                }
                snaps.forEach { s -> Text("${s.label}: ${s.values.size} identifiers", style = MaterialTheme.typography.labelSmall) }
            }
        }
        diff?.let { d ->
            item {
                SectionCard("Changes between last two snapshots (${d.size})") {
                    if (d.isEmpty()) Text("Nothing changed. Make sure the setting was changed between snapshots, or try another range.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            items(d) { ch ->
                SectionCard(ch.request) {
                    Text("before: ${ch.before?.let { Hex.encode(it) } ?: "—"}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Text("after:  ${ch.after?.let { Hex.encode(it) } ?: "—"}", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    ch.changedBytes.forEach { (i, mask) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("byte $i  mask ${Hex.byte(mask)}", Modifier.weight(1f), fontFamily = FontFamily.Monospace)
                            TextButton(onClick = { saving = ch to (i to mask) }) { Text("Save as feature") }
                        }
                    }
                }
            }
        }
    }

    val s = saving
    val m = module
    if (s != null && m != null) SaveFeatureDialog(c, m, s.first, s.second.first, s.second.second) { saving = null }
}

private fun parseRange(text: String): List<IntRange>? {
    val t = text.trim()
    if (t.isEmpty()) return null
    val parts = t.split('-', '–').map { it.trim() }
    val a = parts.getOrNull(0)?.toIntOrNull(16) ?: return null
    val b = parts.getOrNull(1)?.toIntOrNull(16) ?: a
    if (b < a || b - a > 0x3FF) return null // keep scans to ≤1024 ids
    return listOf(a..b)
}

@Composable
private fun SaveFeatureDialog(c: AppController, m: ModuleDef, ch: DidChange, byte: Int, mask: Int, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var before by remember { mutableStateOf("Setting A") }
    var after by remember { mutableStateOf("Setting B") }
    var cat by remember { mutableStateOf(ModuleCategory.BODY) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save to My definitions") },
        text = {
            Column {
                Text("${ch.request} byte $byte mask ${Hex.byte(mask)} in ${m.name}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(name, { name = it }, label = { Text("Feature name (e.g. Auto door lock)") }, singleLine = true)
                OutlinedTextField(before, { before = it }, label = { Text("Label for snapshot-A value") }, singleLine = true)
                OutlinedTextField(after, { after = it }, label = { Text("Label for snapshot-B value") }, singleLine = true)
                Text("Module type", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ModuleCategory.BODY, ModuleCategory.COMFORT, ModuleCategory.INFOTAINMENT).forEach { k ->
                        FilterChip(selected = cat == k, onClick = { cat = k }, label = { Text(k.label) })
                    }
                }
                Text("Saved features are 'experimental' and need Advanced mode to write.", style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                c.saveDiscovered(m, cat, name.trim(), ch, byte, mask, before.trim(), after.trim()); onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TerminalTab(c: AppController) {
    val lines by c.console.collectAsState()
    var cmd by remember { mutableStateOf("") }
    val state = rememberLazyListState()
    LaunchedEffect(lines.size) { if (lines.isNotEmpty()) state.scrollToItem(lines.size - 1) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Raw ELM327 commands (AT…) and read requests (01…, 09…, 22…, 19…). Write services follow the app's safety policy.",
            style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(cmd, { cmd = it }, singleLine = true, modifier = Modifier.weight(1f), label = { Text("Command") })
            Button(onClick = { if (cmd.isNotBlank()) { c.terminal(cmd); cmd = "" } }, modifier = Modifier.padding(start = 8.dp)) { Text("Send") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("ATRV", "ATDP", "ATI", "0100", "0902").forEach { q ->
                TextButton(onClick = { c.terminal(q) }) { Text(q, fontSize = 12.sp) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = state) {
            items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun MonitorTab(c: AppController) {
    val lines by c.monitorLines.collectAsState()
    val on by c.monitoring.collectAsState()
    var filter by remember { mutableStateOf("") }
    var mask by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Passive listen (AT MA). Most cars' OBD ports only carry diagnostic traffic; cheap clones overflow quickly on busy buses — set a filter.",
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(filter, { filter = it }, label = { Text("Filter id") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(mask, { mask = it }, label = { Text("Mask") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Button(onClick = { if (on) c.stopMonitor() else c.startMonitor(filter, mask) }, modifier = Modifier.padding(vertical = 6.dp)) {
            Text(if (on) "Stop" else "Start monitor")
        }
        LazyColumn(Modifier.fillMaxSize()) { items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp) } }
    }
}

@Composable
private fun DemoTab(c: AppController) {
    val sim = c.sim ?: return
    var running by remember { mutableStateOf(sim.engineRunning) }
    var speed by remember { mutableStateOf(sim.speed) }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Engine running", Modifier.weight(1f))
            Switch(running, { running = it; sim.engineRunning = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Vehicle speed: $speed km/h", Modifier.weight(1f))
            TextButton(onClick = { speed = 0; sim.speed = 0 }) { Text("Stop") }
            TextButton(onClick = { speed = 60; sim.speed = 60 }) { Text("60") }
        }
        Text("Doors locked: ${if (sim.doorsLocked) "yes" else "no"} (refresh by switching tabs)", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { sim.storedDtcs.clear(); sim.storedDtcs.addAll(listOf("P0301", "P0420")); sim.bodyDtcs.add("B1234") }) {
            Text("Re-create demo trouble codes")
        }
        Text("Writes log:", style = MaterialTheme.typography.labelMedium)
        sim.writeLog.takeLast(10).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.clickable { }) }
    }
}
