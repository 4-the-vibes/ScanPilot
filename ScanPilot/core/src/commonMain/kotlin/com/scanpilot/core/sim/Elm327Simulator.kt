package com.scanpilot.core.sim

import com.scanpilot.core.transport.ObdTransport
import com.scanpilot.core.util.Hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * A fake ELM327 + car (11-bit CAN) used for Demo mode and automated tests. It answers like a real adapter
 * (headers, ISO-TP multi-frame, NO DATA, '?' for unknown AT commands) so the whole app can be exercised
 * without a vehicle.
 *
 * Simulated modules:
 *   7E0/7E8  engine — mode 01/02/03/04/07/09/0A, UDS 22 F190/F187
 *   7E1/7E9  transmission — a few mode 01 PIDs
 *   740/748  "Demo body module" — UDS sessions, DIDs 0120/0121, write DID (extended session),
 *            I/O control 0300 (door locks), 19/14 DTCs
 */
class Elm327Simulator(
    private val scope: CoroutineScope,
    private val latencyMs: Long = 15,
) : ObdTransport {
    override val displayName = "Demo car (simulated ELM327)"
    private val out = Channel<ByteArray>(Channel.UNLIMITED)
    override val input: ReceiveChannel<ByteArray> = out
    override var isConnected = false; private set

    private val pending = StringBuilder()
    private var echo = true
    private var headers = false
    private var spaces = true
    private var header = "7DF"
    private var tick = 0
    private var monitorJob: Job? = null

    // --- car state
    var storedDtcs = mutableListOf("P0301", "P0420"); private set
    var pendingDtcs = mutableListOf("P0171")
    var bodyDtcs = mutableListOf("B1234")
    var engineRunning = true
    var speed = 0
    private var bodySession = 1
    val bodyDids = linkedMapOf(0x0120 to byteArrayOf(0x03, 0x10, 0x00), 0x0121 to byteArrayOf(0x01))
    var doorsLocked = false; private set
    val writeLog = mutableListOf<String>()

    override suspend fun connect() { isConnected = true }
    override suspend fun close() { isConnected = false; monitorJob?.cancel(); out.close() }

    override suspend fun write(data: ByteArray) {
        monitorJob?.let { if (it.isActive) { it.cancel(); emit("\r>"); monitorJob = null; return } }
        pending.append(data.decodeToString())
        while (true) {
            val i = pending.indexOf("\r")
            if (i < 0) break
            val cmd = pending.substring(0, i).trim()
            pending.deleteRange(0, i + 1)
            delay(latencyMs)
            handle(cmd)
        }
    }

    private fun emit(s: String) { out.trySend(s.encodeToByteArray()) }

    private fun reply(cmd: String, lines: List<String>) {
        val sb = StringBuilder()
        if (echo) sb.append(cmd).append('\r')
        lines.forEach { sb.append(it).append('\r') }
        sb.append("\r>")
        emit(sb.toString())
    }

    private fun handle(raw: String) {
        val cmd = raw.uppercase().replace(" ", "")
        if (cmd.isEmpty()) { reply(raw, listOf("?")); return }
        if (cmd == "ATMA") { startMonitor(); return }
        if (cmd.startsWith("AT")) { reply(raw, at(cmd.substring(2))); return }
        if (!cmd.all { Hex.isHexChar(it) } || cmd.length % 2 != 0) { reply(raw, listOf("?")); return }
        tick++
        val req = Hex.decode(cmd)
        val responses: List<Pair<String, ByteArray>> = when (header) {
            "7DF" -> listOfNotNull(engineObd(req)?.let { "7E8" to it }, transObd(req)?.let { "7E9" to it })
            "7E0" -> listOfNotNull((engineUds(req) ?: engineObd(req))?.let { "7E8" to it })
            "7E1" -> listOfNotNull(transObd(req)?.let { "7E9" to it })
            "740" -> listOfNotNull(body(req)?.let { "748" to it })
            else -> emptyList()
        }
        if (responses.isEmpty()) { reply(raw, listOf("NO DATA")); return }
        reply(raw, responses.flatMap { (h, d) -> frames(h, d) })
    }

    private fun at(c: String): List<String> = when {
        c == "Z" -> { echo = true; headers = false; header = "7DF"; listOf("", "ELM327 v1.5") }
        c == "I" -> listOf("ELM327 v1.5")
        c == "E0" -> { echo = false; listOf("OK") }
        c == "E1" -> { echo = true; listOf("OK") }
        c == "H1" -> { headers = true; listOf("OK") }
        c == "H0" -> { headers = false; listOf("OK") }
        c == "S1" -> { spaces = true; listOf("OK") }
        c == "S0" -> { spaces = false; listOf("OK") }
        c == "RV" -> listOf("12.6V")
        c == "DPN" -> listOf("A6")
        c == "DP" -> listOf("AUTO, ISO 15765-4 (CAN 11/500)")
        c.startsWith("SH") -> { header = c.substring(2); listOf("OK") }
        c.startsWith("CEA") -> listOf("?") // like many clones
        c.startsWith("L") || c.startsWith("AT") || c.startsWith("SP") || c.startsWith("CAF") || c.startsWith("CRA") ||
            c.startsWith("ST") || c.startsWith("FC") || c.startsWith("CF") || c.startsWith("CM") || c.startsWith("CP") ||
            c == "AR" || c == "D" || c == "WS" -> listOf("OK")
        else -> listOf("?")
    }

    private fun startMonitor() {
        if (echo) emit("ATMA\r")
        monitorJob = scope.launch {
            var n = 0
            while (isActive) {
                n++
                emit("1A0 ${Hex.byte(n)} 00 12 34 00 00 00 00\r")
                if (n % 3 == 0) emit("2B0 ${Hex.byte(n * 7)} ${Hex.byte(n)} 00 00 00 00 00 00\r")
                delay(40)
            }
        }
    }

    /** ISO-TP framing as an ELM327 prints it with CAF1 + H1 + S1 (always 8 data bytes, padded). */
    private fun frames(h: String, data: ByteArray): List<String> {
        fun line(bytes: List<Int>): String {
            val padded = bytes + List(8 - bytes.size) { 0x55 }
            val body = Hex.encode(padded, if (spaces) " " else "")
            return if (headers) "$h${if (spaces) " " else ""}$body" else body
        }
        val d = data.map { it.toInt() and 0xFF }
        if (d.size <= 7) return listOf(line(listOf(d.size) + d))
        val res = ArrayList<String>()
        res += line(listOf(0x10 or (d.size shr 8), d.size and 0xFF) + d.take(6))
        var seq = 1; var i = 6
        while (i < d.size) {
            res += line(listOf(0x20 or (seq and 0x0F)) + d.subList(i, minOf(i + 7, d.size)))
            i += 7; seq++
        }
        return res
    }

    // ------------------------------------------------------------------ engine

    private fun wave(period: Int, lo: Double, hi: Double): Double =
        lo + (hi - lo) * (0.5 + 0.5 * sin(2 * PI * (tick % period) / period))

    private fun bytesFor(pid: Int): List<Int>? {
        val rpm = if (engineRunning) wave(80, 750.0, 3200.0) else 0.0
        val spd = if (engineRunning) speed.coerceAtLeast(0) else 0
        return when (pid) {
            0x00 -> listOf(0xBE, 0x3F, 0xB8, 0x13)  // includes 01-05,06-09,0B-11,13-15,1C,1F,20
            0x20 -> listOf(0x80, 0x07, 0xA0, 0x11)  // 21, 2E,2F,30 ... 33, 40
            0x40 -> listOf(0x7A, 0x1C, 0x00, 0x00)  // 42,43,44,45,47, 4C,4D,4E ...
            0x01 -> listOf(0x80 or storedDtcs.size, 0x07, 0x65, 0x21)
            0x04 -> listOf((wave(50, 15.0, 60.0) * 255 / 100).toInt())
            0x05 -> listOf(90 + 40)
            0x06, 0x08 -> listOf(128 + (wave(13, -6.0, 6.0) * 1.28).toInt())
            0x07, 0x09 -> listOf(131)
            0x0B -> listOf(wave(80, 30.0, 95.0).toInt())
            0x0C -> { val v = (rpm * 4).toInt(); listOf(v shr 8, v and 0xFF) }
            0x0D -> listOf(spd)
            0x0E -> listOf((wave(40, 5.0, 30.0) + 64).toInt() * 2)
            0x0F -> listOf(25 + 40)
            0x10 -> { val v = (wave(80, 3.0, 40.0) * 100).toInt(); listOf(v shr 8, v and 0xFF) }
            0x11 -> listOf((wave(80, 12.0, 45.0) * 2.55).toInt())
            0x13 -> listOf(0x33)
            0x14, 0x15 -> listOf((wave(7, 0.1, 0.9) * 200).toInt(), 0xFF)
            0x1C -> listOf(0x01)
            0x1F -> { val v = tick / 4; listOf(v shr 8, v and 0xFF) }
            0x21 -> listOf(0, 42)
            0x2F -> listOf(170)
            0x33 -> listOf(93)
            0x42 -> { val v = if (engineRunning) 14100 else 12500; listOf(v shr 8, v and 0xFF) }
            0x46 -> listOf(-8 + 40)
            0x45 -> listOf(30)
            0x4C -> listOf(40)
            else -> null
        }
    }

    private fun dtcBytes(list: List<String>): List<Int> = list.flatMap { code ->
        val letter = "PCBU".indexOf(code[0])
        val d1 = code[1].digitToInt(16); val d2 = code[2].digitToInt(16)
        listOf((letter shl 6) or (d1 shl 4) or d2, code.substring(3, 5).toInt(16))
    }

    private fun engineObd(r: ByteArray): ByteArray? {
        val sid = r[0].toInt() and 0xFF
        val args = r.drop(1).map { it.toInt() and 0xFF }
        val res: List<Int>? = when (sid) {
            0x01 -> {
                val parts = args.flatMap { pid -> bytesFor(pid)?.let { listOf(pid) + it } ?: emptyList() }
                if (parts.isEmpty()) null else listOf(0x41) + parts
            }
            0x02 -> {
                if (storedDtcs.isEmpty() || args.size < 2) null
                else if (args[0] == 0x02) listOf(0x42, 0x02, 0x00) + dtcBytes(storedDtcs.take(1))
                else bytesFor(args[0])?.let { listOf(0x42, args[0], 0x00) + it }
            }
            0x03 -> listOf(0x43, storedDtcs.size) + dtcBytes(storedDtcs)
            0x07 -> listOf(0x47, pendingDtcs.size) + dtcBytes(pendingDtcs)
            0x0A -> listOf(0x4A, 0)
            0x04 -> { storedDtcs.clear(); pendingDtcs.clear(); listOf(0x44) }
            0x09 -> when (args.firstOrNull()) {
                0x02 -> listOf(0x49, 0x02, 0x01) + VIN.map { it.code }
                0x04 -> listOf(0x49, 0x04, 0x01) + "37805-5G0-A520".padEnd(16, '\u0000').map { it.code }
                0x0A -> listOf(0x49, 0x0A, 0x01) + "ECM-EngineControl".padEnd(20, '\u0000').map { it.code }
                else -> null
            }
            else -> null
        }
        return res?.map { it.toByte() }?.toByteArray()
    }

    private fun transObd(r: ByteArray): ByteArray? {
        if ((r[0].toInt() and 0xFF) != 0x01 || r.size < 2) return null
        val parts = r.drop(1).map { it.toInt() and 0xFF }.flatMap { pid ->
            when (pid) { 0x00 -> listOf(pid, 0x18, 0x00, 0x00, 0x00); 0x04 -> listOf(pid, 40); 0x05 -> listOf(pid, 128); else -> emptyList() }
        }
        return if (parts.isEmpty()) null else (listOf(0x41) + parts).map { it.toByte() }.toByteArray()
    }

    private fun engineUds(r: ByteArray): ByteArray? {
        val d = r.map { it.toInt() and 0xFF }
        return when {
            d == listOf(0x3E, 0x00) -> byteArrayOf(0x7E, 0x00)
            d.size == 3 && d[0] == 0x22 && d[1] == 0xF1 && d[2] == 0x90 -> (listOf(0x62, 0xF1, 0x90) + VIN.map { it.code }).map { it.toByte() }.toByteArray()
            d.size == 3 && d[0] == 0x22 && d[1] == 0xF1 && d[2] == 0x87 -> (listOf(0x62, 0xF1, 0x87) + "37820-5G0-A52".map { it.code }).map { it.toByte() }.toByteArray()
            d.isNotEmpty() && d[0] == 0x2E -> byteArrayOf(0x7F, 0x2E, 0x33)
            d.isNotEmpty() && d[0] in listOf(0x10, 0x19, 0x14) -> neg(d[0], 0x11)
            else -> null
        }
    }

    private fun neg(sid: Int, nrc: Int) = byteArrayOf(0x7F, sid.toByte(), nrc.toByte())

    private fun body(r: ByteArray): ByteArray? {
        val d = r.map { it.toInt() and 0xFF }
        if (d.isEmpty()) return null
        return when (d[0]) {
            0x3E -> byteArrayOf(0x7E, 0x00)
            0x10 -> if (d.size == 2 && d[1] in listOf(1, 3)) { bodySession = d[1]; byteArrayOf(0x50, d[1].toByte(), 0x00, 0x32, 0x01, 0xF4.toByte()) } else neg(0x10, 0x12)
            0x22 -> {
                if (d.size != 3) return neg(0x22, 0x13)
                val did = (d[1] shl 8) or d[2]
                when (did) {
                    0xF190 -> (listOf(0x62, 0xF1, 0x90) + VIN.map { it.code }).map { it.toByte() }.toByteArray()
                    0xF197 -> (listOf(0x62, 0xF1, 0x97) + "DEMO BODY".map { it.code }).map { it.toByte() }.toByteArray()
                    else -> bodyDids[did]?.let { byteArrayOf(0x62, d[1].toByte(), d[2].toByte()) + it } ?: neg(0x22, 0x31)
                }
            }
            0x2E -> {
                if (bodySession != 3) return neg(0x2E, 0x7F)
                if (engineRunning) return neg(0x2E, 0x22)
                val did = (d[1] shl 8) or d[2]
                val cur = bodyDids[did] ?: return neg(0x2E, 0x31)
                if (d.size - 3 != cur.size) return neg(0x2E, 0x13)
                bodyDids[did] = d.drop(3).map { it.toByte() }.toByteArray()
                writeLog += Hex.encode(r, "")
                byteArrayOf(0x6E, d[1].toByte(), d[2].toByte())
            }
            0x2F -> {
                if (bodySession != 3) return neg(0x2F, 0x7F)
                val did = (d[1] shl 8) or d[2]
                if (did != 0x0300 || d.size < 4) return neg(0x2F, 0x31)
                when (d[3]) {
                    0x03 -> { doorsLocked = d.getOrNull(4) == 0x01; writeLog += Hex.encode(r, "") }
                    0x00 -> writeLog += Hex.encode(r, "")
                }
                byteArrayOf(0x6F, d[1].toByte(), d[2].toByte(), d[3].toByte())
            }
            0x19 -> if (d.size >= 3 && d[1] == 0x02) (listOf(0x59, 0x02, 0xFF) + bodyDtcs.flatMap { dtcBytes(listOf(it)) + listOf(0x00, 0x09) }).map { it.toByte() }.toByteArray() else neg(0x19, 0x12)
            0x14 -> { bodyDtcs.clear(); byteArrayOf(0x54) }
            else -> neg(d[0], 0x11)
        }
    }

    companion object {
        const val VIN = "SIMDEMO0000000001"
    }
}
