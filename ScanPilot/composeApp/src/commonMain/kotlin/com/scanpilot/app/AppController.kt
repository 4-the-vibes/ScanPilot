package com.scanpilot.app

import com.scanpilot.core.coding.BackupStore
import com.scanpilot.core.coding.CodingBackup
import com.scanpilot.core.coding.CodingEngine
import com.scanpilot.core.coding.FeatureValue
import com.scanpilot.core.coding.VehicleState
import com.scanpilot.core.coding.WriteGuard
import com.scanpilot.core.elm.AdapterInfo
import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.live.LiveDataEngine
import com.scanpilot.core.live.LiveSource
import com.scanpilot.core.obd.Dtc
import com.scanpilot.core.obd.DtcDatabase
import com.scanpilot.core.obd.DtcKind
import com.scanpilot.core.obd.FreezeFrame
import com.scanpilot.core.obd.ObdService
import com.scanpilot.core.obd.PidRegistry
import com.scanpilot.core.obd.Readiness
import com.scanpilot.core.obd.VehicleIdentity
import com.scanpilot.core.profile.BundledProfiles
import com.scanpilot.core.profile.CodingFeature
import com.scanpilot.core.profile.CodingOption
import com.scanpilot.core.profile.Confidence
import com.scanpilot.core.profile.ModuleCategory
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.profile.VehicleAction
import com.scanpilot.core.profile.VehicleProfile
import com.scanpilot.core.scan.DidChange
import com.scanpilot.core.scan.DidExplorer
import com.scanpilot.core.scan.DidSnapshot
import com.scanpilot.core.scan.FoundModule
import com.scanpilot.core.scan.ModuleScanner
import com.scanpilot.core.scan.ScanRange
import com.scanpilot.core.sim.Elm327Simulator
import com.scanpilot.core.transport.ObdTransport
import com.scanpilot.core.uds.UdsClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed class ConnState {
    data object Disconnected : ConnState()
    data class Connecting(val step: String) : ConnState()
    data class Connected(val device: DeviceInfo, val adapter: AdapterInfo) : ConnState()
    data class Failed(val reason: String) : ConnState()
}

data class Progress(val label: String, val done: Int = 0, val total: Int = 0)

/** Holds the session and all screen state. One instance per app process. */
class AppController(val platform: Platform) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ------------------------------------------------------------------ state
    val conn = MutableStateFlow<ConnState>(ConnState.Disconnected)
    val settings = MutableStateFlow(Settings.parse(platform.readText("settings.properties")))
    val busy = MutableStateFlow<Progress?>(null)
    val message = MutableStateFlow<String?>(null)
    val console = MutableStateFlow<List<String>>(emptyList())
    val devices = MutableStateFlow<List<DeviceInfo>>(emptyList())

    val identity = MutableStateFlow<VehicleIdentity?>(null)
    val supported = MutableStateFlow<Set<Int>>(emptySet())
    val dtcs = MutableStateFlow<List<Dtc>?>(null)
    val freezeFrame = MutableStateFlow<FreezeFrame?>(null)
    val readiness = MutableStateFlow<Readiness?>(null)

    val foundModules = MutableStateFlow<List<FoundModule>>(emptyList())
    val moduleDtcs = MutableStateFlow<Map<String, List<Dtc>>>(emptyMap())

    val featureValues = MutableStateFlow<Map<String, FeatureValue>>(emptyMap())
    val backups = MutableStateFlow<List<CodingBackup>>(emptyList())

    val snapshots = MutableStateFlow<List<DidSnapshot>>(emptyList())
    val diff = MutableStateFlow<List<DidChange>?>(null)
    val monitorLines = MutableStateFlow<List<String>>(emptyList())
    val monitoring = MutableStateFlow(false)

    val userDefs = UserDefinitions({ platform.readText("user_definitions.json") }, { platform.writeText("user_definitions.json", it) })
    val profiles = MutableStateFlow(loadProfiles())
    val activeProfile = MutableStateFlow(profiles.value.first { it.id == "generic" })
    val userProfile = MutableStateFlow(userDefs.profile)

    // ------------------------------------------------------------------ session
    private var transport: ObdTransport? = null
    private var simulator: Elm327Simulator? = null
    var elm: Elm327? = null; private set
    private var obd: ObdService? = null
    var live: LiveDataEngine? = null; private set
    private var coding: CodingEngine? = null
    private var monitorJob: Job? = null
    private var currentJob: Job? = null

    val isDemo: Boolean get() = simulator != null
    val sim: Elm327Simulator? get() = simulator

    private val backupStore = object : BackupStore {
        override suspend fun append(backup: CodingBackup) {
            platform.appendText("backups.jsonl", backup.toJsonLine() + "\n")
            backups.value = all()
        }
        override suspend fun all(): List<CodingBackup> =
            platform.readText("backups.jsonl")?.lines()?.filter { it.isNotBlank() }?.mapNotNull { CodingBackup.fromJsonLine(it) }?.reversed() ?: emptyList()
    }

    init {
        scope.launch { backups.value = backupStore.all() }
        BundledProfiles.load().forEach { p -> p.dtcDescriptions.forEach { (c, d) -> DtcDatabase.register(c, d) } }
    }

    private fun loadProfiles(): List<VehicleProfile> {
        val bundled = BundledProfiles.load()
        val imported = (platform.readText("imported_profiles.json") ?: "")
            .split("\n\u001E\n").filter { it.isNotBlank() }.mapNotNull { runCatching { VehicleProfile.parse(it) }.getOrNull() }
        return bundled.filter { b -> imported.none { it.id == b.id } } + imported
    }

    fun updateSettings(f: (Settings) -> Settings) {
        settings.value = f(settings.value)
        platform.writeText("settings.properties", settings.value.serialize())
    }

    fun toast(s: String) { message.value = s }

    private fun log(dir: Char, text: String) {
        val line = "$dir $text"
        console.update { cur -> if (cur.size > 800) cur.drop(200) + line else cur + line }
    }

    /** Runs one operation at a time, reporting errors as a message instead of crashing. */
    private fun launchOp(label: String, block: suspend () -> Unit) {
        if (busy.value != null) { toast("Busy: ${busy.value?.label}"); return }
        currentJob = scope.launch {
            busy.value = Progress(label)
            try { block() } catch (e: kotlinx.coroutines.CancellationException) {
                toast("$label cancelled")
            } catch (e: Exception) {
                toast(e.message ?: e.toString())
            } finally { busy.value = null }
        }
    }

    fun cancelOp() { currentJob?.cancel() }

    private fun requireObd(): ObdService = obd ?: throw IllegalStateException("Connect to the adapter first")

    // ------------------------------------------------------------------ connection

    fun refreshDevices() = scope.launch {
        val list = ArrayList<DeviceInfo>()
        try {
            if (platform.ensurePermissions()) list += platform.listDevices()
            else toast("Bluetooth permission is needed to list paired adapters")
        } catch (e: Exception) { toast(e.message ?: "Couldn't list devices") }
        val s = settings.value
        list += DeviceInfo("wifi", "Wi-Fi adapter", DeviceKind.WIFI, "${s.wifiHost}:${s.wifiPort}")
        list += DeviceInfo("demo", "Demo car (no adapter needed)", DeviceKind.DEMO)
        devices.value = list
    }

    fun connect(device: DeviceInfo) {
        if (conn.value is ConnState.Connecting) return
        scope.launch {
            disconnectInternal()
            conn.value = ConnState.Connecting("Opening ${device.name}…")
            try {
                val t: ObdTransport = when (device.kind) {
                    DeviceKind.DEMO -> Elm327Simulator(scope).also { simulator = it }
                    DeviceKind.WIFI -> platform.createTransport(device.copy(detail = "${settings.value.wifiHost}:${settings.value.wifiPort}"))
                    else -> platform.createTransport(device)
                }
                transport = t
                t.connect()
                conn.value = ConnState.Connecting("Initialising adapter and detecting protocol…")
                val e = Elm327(t, ::log)
                val info = e.initialize(settings.value.protocol)
                elm = e
                val o = ObdService(e)
                obd = o
                live = LiveDataEngine(o, scope, platform::now)
                coding = CodingEngine(e, backupStore, ::vehicleState, platform::now)
                updateSettings { it.copy(lastDeviceId = device.id) }
                conn.value = ConnState.Connecting("Reading vehicle information…")
                supported.value = runCatching { o.supportedPids() }.getOrDefault(emptySet())
                val id = runCatching { o.identity() }.getOrNull()
                identity.value = id
                selectProfileFor(id?.vin)
                conn.value = ConnState.Connected(device, info)
            } catch (e: Exception) {
                disconnectInternal()
                conn.value = ConnState.Failed(e.message ?: e.toString())
            }
        }
    }

    fun disconnect() = scope.launch { disconnectInternal(); conn.value = ConnState.Disconnected }

    private suspend fun disconnectInternal() {
        monitorJob?.cancel(); monitorJob = null; monitoring.value = false
        live?.stopRecording(); live?.stopAndWait(); live = null
        platform.keepScreenOn(false)
        elm?.close(); transport?.close()
        elm = null; obd = null; coding = null; transport = null; simulator = null
        identity.value = null; dtcs.value = null; freezeFrame.value = null; readiness.value = null
        foundModules.value = emptyList(); moduleDtcs.value = emptyMap(); featureValues.value = emptyMap()
        snapshots.value = emptyList(); diff.value = null; supported.value = emptySet()
    }

    private fun selectProfileFor(vin: String?) {
        val override = settings.value.profileOverride
        val list = profiles.value
        activeProfile.value = list.firstOrNull { it.id == override }
            ?: list.firstOrNull { it.id != "generic" && it.wmi.isNotEmpty() && it.matchesVin(vin) }
            ?: list.first { it.id == "generic" }
    }

    fun chooseProfile(id: String?) {
        updateSettings { it.copy(profileOverride = id) }
        selectProfileFor(identity.value?.vin)
        featureValues.value = emptyMap()
    }

    private suspend fun vehicleState(): VehicleState {
        val o = obd ?: return VehicleState(null, null)
        val v = try { o.readPids(listOf(0x0D, 0x0C)) } catch (_: Exception) { emptyMap() }
        return VehicleState(v[0x0D], v[0x0C])
    }

    // ------------------------------------------------------------------ live data

    fun liveSources(): List<LiveSource> {
        val std = PidRegistry.all.filter { it.pid in supported.value || supported.value.isEmpty() }.map { LiveSource.Standard(it) }
        val ext = (activeProfile.value.pids.map { it to activeProfile.value } + userProfile.value.pids.map { it to userProfile.value })
            .mapNotNull { (p, prof) -> prof.module(p.moduleId)?.let { LiveSource.Extended(p, it) } }
        return std + ext
    }

    fun dashboardSources(): List<LiveSource> {
        val all = liveSources().associateBy { it.key }
        return settings.value.dashboard.mapNotNull { all[it] }
    }

    fun startLive() {
        val l = live ?: return toast("Connect first")
        if (busy.value != null) return toast("Wait for ${busy.value?.label} to finish")
        startLiveInternal(l)
    }

    private fun startLiveInternal(l: LiveDataEngine) {
        l.start(dashboardSources())
        platform.keepScreenOn(true)
    }

    fun stopLive() { live?.stop(); platform.keepScreenOn(false) }

    fun setDashboard(keys: List<String>) {
        updateSettings { it.copy(dashboard = keys) }
        live?.let { if (it.isRunning) startLiveInternal(it) }
    }

    fun toggleRecording() {
        val l = live ?: return
        if (l.isRecording) { l.stopRecording(); toast("Recording saved"); return }
        if (!l.isRunning) startLive()
        val (sink, path) = platform.openCsv("scanpilot_log")
        l.startRecording(sink)
        lastExport.value = path
        toast("Recording to $path")
    }

    val lastExport = MutableStateFlow<String?>(null)

    /** Live polling and other operations share the adapter; pause polling during them. */
    private suspend fun <T> exclusive(block: suspend () -> T): T {
        val l = live
        val wasRunning = l?.isRunning == true
        if (wasRunning) l?.stopAndWait()
        try { return block() } finally { if (wasRunning && l != null) startLiveInternal(l) }
    }

    // ------------------------------------------------------------------ codes

    fun readCodes() = launchOp("Reading codes") {
        exclusive {
            val o = requireObd()
            val all = ArrayList<Dtc>()
            for (k in listOf(DtcKind.STORED, DtcKind.PENDING, DtcKind.PERMANENT)) {
                busy.value = Progress("Reading ${k.label.lowercase()} codes")
                all += runCatching { o.readDtcs(k) }.getOrDefault(emptyList())
            }
            dtcs.value = all
            busy.value = Progress("Reading readiness")
            readiness.value = runCatching { o.readiness() }.getOrNull()
            busy.value = Progress("Reading freeze frame")
            freezeFrame.value = runCatching { o.freezeFrame() }.getOrNull()
        }
    }

    fun clearCodes() = launchOp("Clearing codes") {
        exclusive {
            val o = requireObd()
            val st = vehicleState()
            WriteGuard.checkState(st, requireEngineOff = false)
            if (o.clearDtcs()) toast("Codes cleared. Readiness monitors were reset.") else toast("The ECU didn't confirm the clear")
            dtcs.value = runCatching {
                listOf(DtcKind.STORED, DtcKind.PENDING, DtcKind.PERMANENT).flatMap { o.readDtcs(it) }
            }.getOrNull()
            freezeFrame.value = null
            readiness.value = runCatching { o.readiness() }.getOrNull()
        }
    }

    fun refreshIdentity() = launchOp("Reading vehicle info") {
        exclusive {
            val o = requireObd()
            identity.value = o.identity()
            supported.value = o.supportedPids()
        }
    }

    // ------------------------------------------------------------------ modules

    fun allModules(): List<ModuleDef> {
        val list = (activeProfile.value.modules + userProfile.value.modules).toMutableList()
        foundModules.value.forEach { f -> if (list.none { it.target == f.module.target }) list += f.module }
        return list
    }

    fun scanModules(range: ScanRange) = launchOp("Scanning modules") {
        exclusive {
            val e = elm ?: error("Connect first")
            if (range == ScanRange.PROFILE) foundModules.value = emptyList()
            ModuleScanner(e).scan(range, activeProfile.value.modules + userProfile.value.modules,
                progress = { d, t, c -> busy.value = Progress("Scanning $c", d, t) },
                found = { f -> foundModules.value = foundModules.value.filter { it.module.target != f.module.target } + f },
            )
            toast("Found ${foundModules.value.size} module(s)")
        }
    }

    fun readModuleDtcs(m: ModuleDef) = launchOp("Reading ${m.name} codes") {
        exclusive {
            val uds = UdsClient(elm ?: error("Connect first"), m.target)
            val list = if (m.dialect == "kwp") uds.readDtcsKwp(m.name) else uds.readDtcs(sourceName = m.name)
            moduleDtcs.value = moduleDtcs.value + (m.id to list)
        }
    }

    fun clearModuleDtcs(m: ModuleDef) = launchOp("Clearing ${m.name} codes") {
        exclusive {
            (coding ?: error("Connect first")).clearModuleDtcs(m)
            moduleDtcs.value = moduleDtcs.value - m.id
            toast("${m.name}: codes cleared")
        }
    }

    // ------------------------------------------------------------------ features / actions

    /** Whether the current settings allow *changing* this item. Reading is always allowed. */
    fun canWrite(confidence: Confidence): Boolean =
        confidence == Confidence.VERIFIED || confidence == Confidence.STANDARD || settings.value.advancedMode

    fun moduleFor(profile: VehicleProfile, id: String): ModuleDef? = profile.module(id)

    fun readFeature(profile: VehicleProfile, f: CodingFeature) = launchOp("Reading ${f.name}") {
        exclusive {
            val m = profile.module(f.moduleId) ?: error("Unknown module ${f.moduleId}")
            featureValues.value = featureValues.value + (f.id to coding!!.read(f, m))
        }
    }

    fun writeFeature(profile: VehicleProfile, f: CodingFeature, option: CodingOption) = launchOp("Writing ${f.name}") {
        if (!canWrite(f.confidence)) error("Turn on Advanced mode in Settings to change ${f.confidence.label.lowercase()} features")
        exclusive {
            val m = profile.module(f.moduleId) ?: error("Unknown module ${f.moduleId}")
            val r = coding!!.write(f, m, option, profile.id, identity.value?.vin)
            featureValues.value = featureValues.value + (f.id to r.after)
            toast(if (r.verified) "${f.name}: ${option.label} ✓ (backup saved)" else "${f.name}: written but read-back didn't match — restore from Backups")
        }
    }

    fun restoreBackup(b: CodingBackup) = launchOp("Restoring ${b.featureName}") {
        exclusive {
            val m = allModules().firstOrNull { it.id == b.moduleId || it.target.tx.equals(b.moduleTx, true) }
                ?: error("Module ${b.moduleId} isn't in the current profile — select the profile it was made with")
            val ok = coding!!.restore(b, m)
            toast(if (ok) "Restored ${b.featureName}" else "Restore written but read-back differs")
        }
    }

    fun runAction(profile: VehicleProfile, a: VehicleAction) = launchOp(a.name) {
        if (!canWrite(a.confidence)) error("Turn on Advanced mode in Settings to run ${a.confidence.label.lowercase()} actions")
        exclusive {
            val m = profile.module(a.moduleId) ?: error("Unknown module ${a.moduleId}")
            coding!!.run(a, m) { busy.value = Progress("${a.name}: $it") }
            toast("${a.name}: done")
        }
    }

    // ------------------------------------------------------------------ tools

    fun terminal(cmd: String) = launchOp("Sending $cmd") {
        exclusive {
            val e = elm ?: error("Connect first")
            val c = cmd.trim().uppercase()
            // The terminal can read anything but write services go through the same policy as the rest of the app.
            if (!c.startsWith("AT") && c.isNotEmpty()) {
                val bytes = runCatching { com.scanpilot.core.util.Hex.decode(c) }.getOrNull() ?: error("Not hex: $cmd")
                val sid = bytes[0].toInt() and 0xFF
                if (sid !in TERMINAL_READ_SERVICES) {
                    WriteGuard.checkRequest(bytes)
                    WriteGuard.checkState(vehicleState(), requireEngineOff = false)
                    if (!settings.value.advancedMode) error("Raw write/control services need Advanced mode")
                }
            }
            if (c.startsWith("ATMA")) error("Use the Bus monitor tab for AT MA")
            e.command(cmd, 5000)
        }
    }

    fun snapshot(m: ModuleDef, kwp: Boolean, preset: List<IntRange>, extended: Boolean) = launchOp("Snapshot") {
        exclusive {
            val label = "Snapshot ${('A' + snapshots.value.size)}"
            val s = DidExplorer(elm ?: error("Connect first")).snapshot(m, label, kwp, preset, extended) { d, t ->
                busy.value = Progress("$label: ${m.name}", d, t)
            }
            snapshots.value = snapshots.value + s
            toast("$label: ${s.values.size} identifiers answered")
            if (snapshots.value.size >= 2) {
                val a = snapshots.value[snapshots.value.size - 2]; val b = snapshots.value.last()
                if (a.module.target == b.module.target) diff.value = DidExplorer.diff(a, b)
            }
        }
    }

    fun clearSnapshots() { snapshots.value = emptyList(); diff.value = null }

    fun saveDiscovered(module: ModuleDef, category: ModuleCategory, name: String, change: DidChange, byteIndex: Int, mask: Int,
                       labelBefore: String, labelAfter: String) {
        try {
            if (!category.writable) error("Pick Body, Comfort or Infotainment")
            if (WriteGuard.isProtectedAddress(module.target)) error("${module.target.tx} is a powertrain address; it can't be coded")
            val before = change.before?.getOrNull(byteIndex)?.toInt()?.and(mask) ?: error("No 'before' value")
            val after = change.after?.getOrNull(byteIndex)?.toInt()?.and(mask) ?: error("No 'after' value")
            userDefs.addFeature(module, category, name, change.request, byteIndex, mask, listOf(labelBefore to before, labelAfter to after))
            userProfile.value = userDefs.profile
            toast("Saved \"$name\" to My definitions")
        } catch (e: Exception) { toast(e.message ?: "Couldn't save") }
    }

    fun saveUserDefinitions(text: String): Boolean = try {
        userDefs.replace(text); userProfile.value = userDefs.profile; toast("My definitions saved"); true
    } catch (e: Exception) { toast("Invalid definitions: ${e.message}"); false }

    fun importProfile(text: String): Boolean = try {
        val p = VehicleProfile.parse(text)
        val existing = platform.readText("imported_profiles.json") ?: ""
        val kept = existing.split("\n\u001E\n").filter { it.isNotBlank() && runCatching { VehicleProfile.parse(it).id != p.id }.getOrDefault(false) }
        platform.writeText("imported_profiles.json", (kept + text).joinToString("\n\u001E\n"))
        profiles.value = loadProfiles()
        selectProfileFor(identity.value?.vin)
        toast("Imported profile ${p.name}")
        true
    } catch (e: Exception) { toast("Couldn't import: ${e.message}"); false }

    fun startMonitor(filter: String?, mask: String?) {
        val e = elm ?: return toast("Connect first")
        if (busy.value != null) return toast("Busy")
        stopLive()
        monitorLines.value = emptyList()
        monitoring.value = true
        monitorJob = scope.launch {
            try {
                live?.stopAndWait()
                e.monitor(filter?.takeIf { it.isNotBlank() }, mask?.takeIf { it.isNotBlank() }) { line ->
                    monitorLines.update { cur -> if (cur.size >= 500) cur.drop(100) + line else cur + line }
                }
            } catch (ex: Exception) {
                if (ex !is kotlinx.coroutines.CancellationException) toast(ex.message ?: "Monitor stopped")
            } finally { monitoring.value = false }
        }
    }

    fun stopMonitor() { monitorJob?.cancel(); monitorJob = null }

    companion object {
        /** Read-only services the terminal may send freely. */
        val TERMINAL_READ_SERVICES = setOf(0x01, 0x02, 0x03, 0x05, 0x06, 0x07, 0x09, 0x0A, 0x18, 0x19, 0x1A, 0x21, 0x22, 0x3E)
    }
}
