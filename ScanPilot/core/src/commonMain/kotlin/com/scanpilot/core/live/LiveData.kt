package com.scanpilot.core.live

import com.scanpilot.core.obd.ObdService
import com.scanpilot.core.obd.PidDef
import com.scanpilot.core.profile.ExtendedPid
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.uds.UdsClient
import com.scanpilot.core.util.fmt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Anything that can be shown on a gauge. */
sealed class LiveSource {
    abstract val key: String
    abstract val name: String
    abstract val shortName: String
    abstract val unit: String
    abstract val min: Double
    abstract val max: Double

    class Standard(val def: PidDef) : LiveSource() {
        override val key get() = def.id
        override val name get() = def.name
        override val shortName get() = def.shortName
        override val unit get() = def.unit
        override val min get() = def.min
        override val max get() = def.max
    }

    class Extended(val pid: ExtendedPid, val module: ModuleDef) : LiveSource() {
        override val key get() = "x:" + pid.id
        override val name get() = pid.name
        override val shortName get() = pid.name
        override val unit get() = pid.unit
        override val min get() = pid.min
        override val max get() = pid.max
    }

    /** Values computed by the app (fuel economy). */
    class Derived(override val key: String, override val name: String, override val shortName: String,
                  override val unit: String, override val min: Double, override val max: Double) : LiveSource()
}

data class Sample(val t: Long, val v: Double)

data class TripStats(
    val distanceKm: Double = 0.0,
    val fuelL: Double = 0.0,
    val durationS: Double = 0.0,
    val instantLPer100: Double? = null,
    val fuelRateLph: Double? = null,
) {
    val avgLPer100: Double? get() = if (distanceKm > 0.1) fuelL / distanceKm * 100 else null
    val avgSpeedKmh: Double? get() = if (durationS > 1) distanceKm / (durationS / 3600) else null
}

/** Receives one row per poll cycle while recording. Platform code writes it to a CSV file. */
interface LogSink {
    fun header(columns: List<String>)
    fun row(timestamp: Long, values: List<String>)
    fun close()
}

class LiveDataEngine(
    private val obd: ObdService,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val historySize: Int = 600,
) {
    private val _values = MutableStateFlow<Map<String, Double>>(emptyMap())
    val values: StateFlow<Map<String, Double>> = _values

    private val _trip = MutableStateFlow(TripStats())
    val trip: StateFlow<TripStats> = _trip

    private val _rate = MutableStateFlow(0.0)
    /** Poll cycles per second — useful to see if the adapter is the bottleneck. */
    val rate: StateFlow<Double> = _rate

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _history = MutableStateFlow<Map<String, List<Sample>>>(emptyMap())
    /** Recent samples per source key (immutable snapshots, safe to read from the UI). */
    val historyFlow: StateFlow<Map<String, List<Sample>>> = _history
    private var job: Job? = null
    private var sink: LogSink? = null
    private var sources: List<LiveSource> = emptyList()

    val isRunning: Boolean get() = job?.isActive == true

    fun history(key: String): List<Sample> = _history.value[key] ?: emptyList()

    fun start(selection: List<LiveSource>) {
        stop()
        sources = selection
        val std = selection.filterIsInstance<LiveSource.Standard>().map { it.def.pid }.toMutableList()
        // Always poll speed + MAF/fuel rate for trip computer when available.
        val extra = listOf(0x0D, 0x10, 0x5E).filter { it !in std }
        val ext = selection.filterIsInstance<LiveSource.Extended>()

        job = scope.launch {
            val supported = try { obd.supportedPids() } catch (e: Exception) { emptySet() }
            val pids = std + extra.filter { it in supported }
            var lastT = clock()
            var cycles = 0; var rateT = lastT
            while (isActive) {
                try {
                    val map = HashMap<String, Double>()
                    obd.readPids(pids).forEach { (pid, v) -> map["01" + pid.toString(16).uppercase().padStart(2, '0')] = v }
                    for (e in ext) {
                        try {
                            val uds = UdsClient(obd.elm, e.module.target)
                            val r = uds.request(e.pid.requestBytes, 200)
                            map[e.key] = e.pid.formula.eval(r.copyOfRange(e.pid.requestBytes.size, r.size))
                        } catch (_: Exception) { /* skip this cycle */ }
                    }
                    val now = clock()
                    updateTrip(map, (now - lastT) / 1000.0)
                    lastT = now
                    _values.value = map
                    pushAll(map, now)
                    sink?.row(now, sources.map { s -> map[s.key]?.fmt(3) ?: "" })
                    _error.value = null
                    cycles++
                    if (now - rateT >= 2000) { _rate.value = cycles * 1000.0 / (now - rateT); cycles = 0; rateT = now }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _error.value = e.message
                    delay(500)
                }
            }
        }
    }

    private fun pushAll(map: Map<String, Double>, now: Long) {
        val h = _history.value.toMutableMap()
        map.forEach { (k, v) ->
            val old = h[k] ?: emptyList()
            h[k] = (if (old.size >= historySize) old.drop(old.size - historySize + 1) else old) + Sample(now, v)
        }
        _history.value = h
    }

    private fun updateTrip(map: Map<String, Double>, dtS: Double) {
        if (dtS <= 0 || dtS > 10) return
        val speed = map["010D"] ?: return
        // Fuel rate: direct PID 5E, else from MAF assuming stoichiometric gasoline (14.7:1, 737 g/L).
        val lph = map["015E"] ?: map["0110"]?.let { maf -> maf * 3600.0 / (14.7 * 737.0) }
        val t = _trip.value
        val dist = speed * dtS / 3600.0
        val fuel = (lph ?: 0.0) * dtS / 3600.0
        val inst = if (lph != null && speed > 3) lph / speed * 100.0 else null
        _trip.value = t.copy(
            distanceKm = t.distanceKm + dist, fuelL = t.fuelL + fuel, durationS = t.durationS + dtS,
            instantLPer100 = inst, fuelRateLph = lph,
        )
    }

    fun resetTrip() { _trip.value = TripStats() }

    fun startRecording(s: LogSink) {
        sink?.close()
        s.header(sources.map { "${it.shortName} (${it.unit})" })
        sink = s
    }

    fun stopRecording() { sink?.close(); sink = null }
    val isRecording: Boolean get() = sink != null

    fun stop() {
        job?.cancel(); job = null
    }

    /** Stops polling and waits until the current poll cycle has finished with the adapter. */
    suspend fun stopAndWait() {
        val j = job ?: return
        job = null
        j.cancel(); j.join()
    }
}
