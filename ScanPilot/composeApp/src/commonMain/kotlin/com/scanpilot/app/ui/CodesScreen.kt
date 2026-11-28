package com.scanpilot.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.scanpilot.app.AppController
import com.scanpilot.app.Units
import com.scanpilot.core.obd.Dtc
import com.scanpilot.core.obd.DtcKind

@Composable
fun CodesScreen(c: AppController) {
    val dtcs by c.dtcs.collectAsState()
    val ff by c.freezeFrame.collectAsState()
    val rd by c.readiness.collectAsState()
    val settings by c.settings.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { c.readCodes() }) { Text("Read codes") }
                OutlinedButton(onClick = { confirmClear = true }, enabled = dtcs != null) { Text("Clear engine codes") }
            }
        }
        rd?.let { r ->
            item {
                SectionCard("Status") {
                    KeyValue("Check engine light", if (r.milOn) "ON" else "off")
                    KeyValue("Confirmed codes (ECU count)", r.dtcCount.toString())
                    KeyValue("Engine type", if (r.compressionIgnition) "Diesel (compression)" else "Gasoline (spark)")
                    val inc = r.incomplete
                    Text(
                        if (inc.isEmpty()) "All supported readiness monitors complete — ready for an emissions test."
                        else "Not ready: ${inc.joinToString { it.name }}",
                        color = if (inc.isEmpty()) Ok else MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            item {
                SectionCard("Readiness monitors") {
                    r.monitors.filter { it.available }.forEach { m -> KeyValue(m.name, if (m.complete) "✓ complete" else "… incomplete") }
                    val na = r.monitors.filter { !it.available }.map { it.name }
                    if (na.isNotEmpty()) Text("Not supported: ${na.joinToString()}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val list = dtcs
        if (list == null) {
            item { Text("Tap Read codes. Ignition must be ON.", Modifier.padding(8.dp)) }
        } else {
            for (kind in listOf(DtcKind.STORED, DtcKind.PENDING, DtcKind.PERMANENT)) {
                val ofKind = list.filter { it.kind == kind }
                item {
                    SectionCard("${kind.label} (${ofKind.size})") {
                        if (ofKind.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall)
                        ofKind.forEach { DtcRow(it) }
                        if (kind == DtcKind.PERMANENT && ofKind.isNotEmpty()) Text(
                            "Permanent codes can't be cleared with a scan tool. They clear themselves after the fault is fixed and the monitor passes.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        ff?.let { f ->
            item {
                SectionCard("Freeze frame${f.dtc?.let { " — $it" } ?: ""}") {
                    Text("Sensor values at the moment the code set:", style = MaterialTheme.typography.bodySmall)
                    f.values.forEach { (pid, v) ->
                        val s = Units.show(v, pid.unit, settings.imperial)
                        KeyValue(pid.name, "${formatValue(s.value)} ${s.unit}")
                    }
                }
            }
        }
    }

    if (confirmClear) ConfirmDialog(
        title = "Clear engine codes?",
        text = "This erases stored and pending codes and freeze-frame data, turns off the check-engine light and RESETS all readiness monitors. " +
            "The vehicle will show 'not ready' for an emissions test until it has been driven through its monitors (usually a few days). " +
            "If the fault is still present the code will come back.\n\nVehicle must be stopped. Ignition ON; engine off is recommended.",
        confirm = "Clear codes", danger = true,
        onConfirm = { c.clearCodes() }, onDismiss = { confirmClear = false },
    )
}

@Composable
fun DtcRow(d: Dtc) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row {
            Text(d.displayCode, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp))
            Text(d.description, modifier = Modifier.weight(1f))
        }
        Text(listOfNotNull(d.source, d.statusText?.takeIf { it.isNotBlank() }).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
    }
}
