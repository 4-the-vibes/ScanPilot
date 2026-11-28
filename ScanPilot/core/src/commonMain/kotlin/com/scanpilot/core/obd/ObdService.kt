package com.scanpilot.core.obd

import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.elm.EcuMessage
import com.scanpilot.core.elm.ElmNoDataException
import com.scanpilot.core.util.Hex
import com.scanpilot.core.util.u

data class MonitorStatus(val name: String, val available: Boolean, val complete: Boolean)

data class Readiness(
    val milOn: Boolean,
    val dtcCount: Int,
    val compressionIgnition: Boolean,
    val monitors: List<MonitorStatus>,
) {
    val incomplete: List<MonitorStatus> get() = monitors.filter { it.available && !it.complete }
}

data class FreezeFrame(val dtc: String?, val values: List<Pair<PidDef, Double>>)

data class VehicleIdentity(
    val vin: String?,
    val calibrationIds: List<String>,
    val ecuNames: List<String>,
    val modules: List<String>,
)

/** SAE J1979 (OBD2) services: modes 01, 02, 03, 04, 07, 09, 0A. */
class ObdService(val elm: Elm327) {

    private val supportedCache = HashMap<String, HashSet<Int>>() // ecu header -> PIDs

    val isCan: Boolean get() = elm.obdProtocol.isCan

    private fun positive(msgs: List<EcuMessage>, service: Int): List<EcuMessage> =
        msgs.filter { it.data.isNotEmpty() && it.data.u(0) == service + 0x40 }

    // ---------------------------------------------------------------- mode 01

    /** Union of supported mode 01 PIDs across all responding ECUs (0100, 0120, ...). */
    suspend fun supportedPids(): Set<Int> {
        if (supportedCache.isNotEmpty()) return supportedCache.values.flatten().toSet()
        var base = 0x00
        while (base <= 0xC0) {
            val msgs = positive(elm.obdRequest("01" + Hex.byte(base)), 0x01)
            if (msgs.isEmpty()) break
            var more = false
            for (m in msgs) {
                if (m.data.size < 6 || m.data.u(1) != base) continue
                val set = supportedCache.getOrPut(m.header) { HashSet() }
                for (i in 0 until 32) {
                    val byte = m.data.u(2 + i / 8)
                    if (byte and (0x80 shr (i % 8)) != 0) set += base + i + 1
                }
                if (base + 0x20 in set) more = true
            }
            if (!more) break
            base += 0x20
        }
        return supportedCache.values.flatten().toSet()
    }

    fun ecuHeaders(): Set<String> = supportedCache.keys

    /** Reads up to 6 PIDs in one request when on CAN (much faster). Returns decoded values per PID. */
    suspend fun readPids(pids: List<Int>): Map<Int, Double> {
        if (pids.isEmpty()) return emptyMap()
        val out = HashMap<Int, Double>()
        val batches = if (isCan) pids.chunked(6) else pids.map { listOf(it) }
        for (batch in batches) {
            val req = "01" + batch.joinToString("") { Hex.byte(it) }
            val msgs = try { positive(elm.obdRequest(req), 0x01) } catch (_: ElmNoDataException) { emptyList() }
            for (m in msgs) decodeMulti(m.data, 1, out)
        }
        return out
    }

    /** Walks "41 PID data PID data ..." (or "42 PID FRAME data" when [skipFrame]). */
    private fun decodeMulti(data: ByteArray, start: Int, out: MutableMap<Int, Double>, skipFrame: Boolean = false) {
        var i = start
        while (i < data.size) {
            val pid = data.u(i)
            val len = PidRegistry.dataLength(pid) ?: return
            val dataStart = i + 1 + if (skipFrame) 1 else 0
            if (dataStart + len > data.size) return
            val def = PidRegistry[pid]
            if (def != null) {
                val v = try { def.decode(data.copyOfRange(dataStart, dataStart + len)) } catch (_: Exception) { Double.NaN }
                // When several ECUs answer the same PID keep the first (normally the engine ECU).
                if (!out.containsKey(pid)) out[pid] = v
            }
            i = dataStart + len
        }
    }

    suspend fun readiness(): Readiness? {
        val m = positive(elm.obdRequest("0101"), 0x01).firstOrNull { it.data.size >= 6 && it.data.u(1) == 0x01 } ?: return null
        val a = m.data.u(2); val b = m.data.u(3); val c = m.data.u(4); val d = m.data.u(5)
        val diesel = b and 0x08 != 0
        val mon = ArrayList<MonitorStatus>()
        fun add(name: String, avail: Boolean, incomplete: Boolean) { mon += MonitorStatus(name, avail, !incomplete) }
        add("Misfire", b and 0x01 != 0, b and 0x10 != 0)
        add("Fuel system", b and 0x02 != 0, b and 0x20 != 0)
        add("Components", b and 0x04 != 0, b and 0x40 != 0)
        val names = if (!diesel) listOf("Catalyst", "Heated catalyst", "Evaporative system", "Secondary air", "A/C refrigerant", "O2 sensor", "O2 sensor heater", "EGR/VVT")
            else listOf("NMHC catalyst", "NOx/SCR", "Reserved", "Boost pressure", "Reserved", "Exhaust gas sensor", "PM filter", "EGR/VVT")
        for (bit in 0 until 8) {
            if (names[bit] == "Reserved") continue
            add(names[bit], c and (1 shl bit) != 0, d and (1 shl bit) != 0)
        }
        return Readiness(a and 0x80 != 0, a and 0x7F, diesel, mon)
    }

    // ---------------------------------------------------------------- DTCs

    /** mode 03 = stored, 07 = pending, 0A = permanent */
    suspend fun readDtcs(kind: DtcKind): List<Dtc> {
        val mode = when (kind) { DtcKind.STORED -> 0x03; DtcKind.PENDING -> 0x07; DtcKind.PERMANENT -> 0x0A; else -> error("module DTCs use UDS") }
        val msgs = positive(elm.obdRequest(Hex.byte(mode), 5000), mode)
        val out = LinkedHashMap<String, Dtc>()
        for (m in msgs) {
            // CAN responses carry a count byte after the service id; legacy protocols don't.
            var i = if (isCan) 2 else 1
            while (i + 1 < m.data.size) {
                Dtc.decode(m.data.u(i), m.data.u(i + 1))?.let { code ->
                    out.getOrPut(code + m.header) { Dtc(code, kind, ecuName(m.header)) }
                }
                i += 2
            }
        }
        return out.values.toList()
    }

    /** Mode 04: clears stored/pending codes, freeze frames and resets readiness monitors. Permanent codes stay. */
    suspend fun clearDtcs(): Boolean {
        val msgs = elm.obdRequest("04", 6000)
        return positive(msgs, 0x04).isNotEmpty()
    }

    // ---------------------------------------------------------------- freeze frame

    suspend fun freezeFrame(): FreezeFrame? {
        val dtcMsg = positive(elm.obdRequest("020200"), 0x02).firstOrNull { it.data.size >= 5 }
        val dtc = dtcMsg?.let { Dtc.decode(it.data.u(3), it.data.u(4)) }
        if (dtcMsg == null || dtc == null) return null
        val supported = supportedPids()
        val wanted = PidRegistry.all.filter { it.pid in supported }.map { it.pid }
        val values = HashMap<Int, Double>()
        // Mode 02 needs the frame number after each PID; request one PID at a time for compatibility.
        for (pid in wanted) {
            val m = positive(elm.obdRequest("02" + Hex.byte(pid) + "00"), 0x02).firstOrNull() ?: continue
            decodeMulti(m.data, 1, values, skipFrame = true)
        }
        return FreezeFrame(dtc, wanted.mapNotNull { p -> values[p]?.let { PidRegistry[p]!! to it } })
    }

    // ---------------------------------------------------------------- mode 09

    suspend fun identity(): VehicleIdentity {
        val vin = try {
            positive(elm.obdRequest("0902", 5000), 0x09).firstOrNull()?.let { ascii(it.data, if (isCan) 3 else 3) }
        } catch (_: Exception) { null }
        val cal = try {
            positive(elm.obdRequest("0904", 5000), 0x09).flatMap { m ->
                val body = m.data.copyOfRange(minOf(3, m.data.size), m.data.size)
                body.toList().chunked(16).map { ch -> ascii(ch.toByteArray(), 0) }.filter { it.isNotBlank() }
            }
        } catch (_: Exception) { emptyList() }
        val names = try {
            positive(elm.obdRequest("090A", 5000), 0x09).map { "${ecuName(it.header)}: ${ascii(it.data, 3)}" }
        } catch (_: Exception) { emptyList() }
        return VehicleIdentity(vin?.takeIf { it.length >= 11 }, cal, names, ecuHeaders().map { ecuName(it) })
    }

    private fun ascii(data: ByteArray, from: Int): String =
        data.drop(from).map { it.toInt() and 0xFF }.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()

    fun ecuName(header: String): String = when (header) {
        "7E8", "18DAF110" -> "Engine ($header)"
        "7E9", "18DAF118" -> "Transmission ($header)"
        "7EA" -> "ECU #3 ($header)"
        "7EB" -> "ECU #4 ($header)"
        else -> "ECU $header"
    }
}
