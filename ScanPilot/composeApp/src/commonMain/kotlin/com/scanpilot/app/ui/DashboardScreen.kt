package com.scanpilot.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.scanpilot.app.AppController
import com.scanpilot.app.Units
import com.scanpilot.core.live.LiveSource
import com.scanpilot.core.util.fmt

@Composable
fun DashboardScreen(c: AppController, wide: Boolean) {
    val engine = c.live ?: run { Text("Connect to an adapter first", Modifier.padding(16.dp)); return }
    val values by engine.values.collectAsState()
    val history by engine.historyFlow.collectAsState()
    val trip by engine.trip.collectAsState()
    val rate by engine.rate.collectAsState()
    val error by engine.error.collectAsState()
    val settings by c.settings.collectAsState()
    var running by remember { mutableStateOf(engine.isRunning) }
    var recording by remember { mutableStateOf(engine.isRecording) }
    var tab by remember { mutableStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    val sources = remember(settings.dashboard, c.supported.value) { c.dashboardSources() }
    val imp = settings.imperial

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { if (running) c.stopLive() else c.startLive(); running = !running }) { Text(if (running) "Stop" else "Start") }
            OutlinedButton(onClick = { c.toggleRecording(); recording = engine.isRecording; running = engine.isRunning }) {
                Text(if (recording) "■ Stop log" else "● Record CSV")
            }
            OutlinedButton(onClick = { editing = true }) { Text("PIDs") }
            if (running) Text("${rate.fmt(1)} Hz", style = MaterialTheme.typography.labelSmall)
        }
        error?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodySmall) }
        TabRow(selectedTabIndex = tab) {
            listOf("Gauges", "Graphs", "Trip").forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> LazyVerticalGrid(GridCells.Adaptive(if (wide) 190.dp else 150.dp), Modifier.fillMaxSize()) {
                items(sources) { s ->
                    val v = values[s.key]
                    val shown = v?.let { Units.show(it, s.unit, imp) }
                    val (lo, hi) = Units.range(s.min, s.max, s.unit, imp)
                    Gauge(shown?.value, lo, hi, s.shortName, shown?.unit ?: Units.show(0.0, s.unit, imp).unit)
                }
            }
            1 -> LazyColumn(Modifier.fillMaxSize()) {
                items(sources) { s ->
                    val v = values[s.key]
                    val unit = Units.show(0.0, s.unit, imp).unit
                    SectionCard("${s.name}: ${v?.let { formatValue(Units.show(it, s.unit, imp).value) } ?: "—"} $unit") {
                        val (lo, hi) = Units.range(s.min, s.max, s.unit, imp)
                        LineChart(history[s.key] ?: emptyList(), lo, hi, Modifier.height(110.dp)) { Units.show(it, s.unit, imp).value }
                    }
                }
            }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                item {
                    SectionCard("Trip computer", action = { TextButton(onClick = { engine.resetTrip() }) { Text("Reset") } }) {
                        fun show(v: Double?, unit: String) = v?.let { val s = Units.show(it, unit, imp); "${formatValue(s.value)} ${s.unit}" } ?: "—"
                        KeyValue("Instant economy", show(trip.instantLPer100, "L/100km"))
                        KeyValue("Average economy", show(trip.avgLPer100, "L/100km"))
                        KeyValue("Fuel rate", show(trip.fuelRateLph, "L/h"))
                        KeyValue("Distance", show(trip.distanceKm, "km"))
                        KeyValue("Fuel used", show(trip.fuelL, "L"))
                        KeyValue("Average speed", show(trip.avgSpeedKmh, "km/h"))
                        KeyValue("Time", "${(trip.durationS / 60).fmt(1)} min")
                        Text(
                            "Uses the fuel-rate PID when the engine reports it, otherwise MAF with a gasoline stoichiometric model (14.7:1). " +
                                "Expect ±5–10 % vs. the pump. Live data must be running.",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }
    }

    if (editing) PidPicker(c, settings.dashboard, onDismiss = { editing = false }) { keys -> c.setDashboard(keys); editing = false }
}

@Composable
private fun PidPicker(c: AppController, current: List<String>, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    val all: List<LiveSource> = remember { c.liveSources() }
    val selected = remember { mutableStateListOf<String>().apply { addAll(current) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dashboard PIDs (${selected.size})") },
        text = {
            LazyColumn(Modifier.heightIn(max = 460.dp)) {
                items(all) { s ->
                    Row(Modifier.fillMaxWidth().clickable { if (s.key in selected) selected.remove(s.key) else selected.add(s.key) },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = s.key in selected, onCheckedChange = null)
                        Column {
                            Text(s.name)
                            Text(if (s is LiveSource.Extended) "${s.module.name} · ${s.pid.request}" else "Mode 01 · PID ${s.key.drop(2)}",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(selected.toList()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
