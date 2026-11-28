package com.scanpilot.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.scanpilot.app.AppController
import com.scanpilot.app.ConnState

enum class Screen(val label: String, val icon: ImageVector) {
    DASHBOARD("Live", Icons.Filled.Speed),
    CODES("Codes", Icons.Filled.Warning),
    VEHICLE("Vehicle", Icons.Filled.DirectionsCar),
    FEATURES("Features", Icons.Filled.Tune),
    TOOLS("Tools", Icons.Filled.Build),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App(c: AppController, wide: Boolean = false) {
    ScanPilotTheme {
        var screen by remember { mutableStateOf(Screen.DASHBOARD) }
        var showSettings by remember { mutableStateOf(false) }
        var showConnect by remember { mutableStateOf(false) }
        val conn by c.conn.collectAsState()
        val busy by c.busy.collectAsState()
        val msg by c.message.collectAsState()
        val snackbar = remember { SnackbarHostState() }

        LaunchedEffect(msg) {
            val m = msg ?: return@LaunchedEffect
            snackbar.showSnackbar(m)
            c.message.value = null
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("ScanPilot")
                            Text(
                                when (val s = conn) {
                                    is ConnState.Connected -> "${s.device.name} · ${s.adapter.protocol.label}"
                                    is ConnState.Connecting -> s.step
                                    is ConnState.Failed -> "Not connected"
                                    ConnState.Disconnected -> "Not connected"
                                },
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    },
                    actions = {
                        TextButton(onClick = { showConnect = true }) {
                            Text(if (conn is ConnState.Connected) "Connection" else "Connect")
                        }
                        IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, "Settings") }
                    },
                )
            },
            bottomBar = {
                if (!wide && !showSettings && !(showConnect || conn !is ConnState.Connected)) {
                    NavigationBar {
                        Screen.entries.forEach { s ->
                            NavigationBarItem(selected = screen == s, onClick = { screen = s },
                                icon = { Icon(s.icon, s.label) }, label = { Text(s.label) })
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                busy?.let { b ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(b.label, style = MaterialTheme.typography.labelMedium)
                            if (b.total > 0) LinearProgressIndicator(progress = { b.done.toFloat() / b.total }, modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        TextButton(onClick = { c.cancelOp() }) { Text("Cancel") }
                    }
                }
                Row(Modifier.fillMaxSize()) {
                    val showNav = wide && !showSettings && !(showConnect || conn !is ConnState.Connected)
                    if (showNav) {
                        NavigationRail {
                            Screen.entries.forEach { s ->
                                NavigationRailItem(selected = screen == s, onClick = { screen = s },
                                    icon = { Icon(s.icon, s.label) }, label = { Text(s.label) })
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = 1100.dp).fillMaxSize()) {
                            when {
                                showSettings -> SettingsScreen(c) { showSettings = false }
                                showConnect || conn !is ConnState.Connected -> ConnectScreen(c, onDone = { showConnect = false })
                                else -> when (screen) {
                                    Screen.DASHBOARD -> DashboardScreen(c, wide)
                                    Screen.CODES -> CodesScreen(c)
                                    Screen.VEHICLE -> VehicleScreen(c)
                                    Screen.FEATURES -> FeaturesScreen(c)
                                    Screen.TOOLS -> ToolsScreen(c)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
