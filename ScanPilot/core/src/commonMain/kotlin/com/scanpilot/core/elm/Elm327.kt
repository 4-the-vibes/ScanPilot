package com.scanpilot.core.elm

import com.scanpilot.core.transport.ObdTransport
import com.scanpilot.core.util.Hex
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

data class AdapterInfo(
    val version: String,
    val protocol: ElmProtocol,
    val voltage: String?,
    val isLikelyClone: Boolean,
    val supportsCra: Boolean,
    val supportsCea: Boolean,
)

/**
 * Driver for ELM327 and compatible adapters (genuine ELM, STN11xx/OBDLink, and the many v1.5/v2.1 clones).
 *
 * All traffic is serialised through one [Mutex]; callers can use it from any coroutine.
 * Every request/response is reported to [log] so the app can show a terminal view.
 */
class Elm327(
    private val transport: ObdTransport,
    private val log: (direction: Char, text: String) -> Unit = { _, _ -> },
) {
    private val mutex = Mutex()

    var protocol: ElmProtocol = ElmProtocol.UNKNOWN
        private set
    /** Protocol the vehicle's OBD side was detected on (we return to it after talking to other modules). */
    var obdProtocol: ElmProtocol = ElmProtocol.UNKNOWN
        private set
    var info: AdapterInfo? = null
        private set

    private var activeTarget: EcuTarget? = null
    /** Set when something (monitor, raw terminal AT commands) may have changed header/filter state. */
    private var addressingDirty = true
    private var activeTimeout: Int = -1
    private var supportsCra = true
    private var supportsCea = true

    // ---------------------------------------------------------------- low level

    /** Sends one raw line (AT command or hex request) and returns the cleaned reply lines. */
    suspend fun command(cmd: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<String> =
        mutex.withLock {
            if (cmd.trim().startsWith("AT", ignoreCase = true)) { addressingDirty = true; activeTimeout = -1 }
            exchange(cmd, timeoutMs)
        }

    /**
     * One command/response round trip. Runs non-cancellably once started: abandoning a command half-way would
     * leave its late reply in the stream to be mistaken for the next command's answer.
     */
    private suspend fun exchange(cmd: String, timeoutMs: Long): List<String> = withContext(NonCancellable) {
        exchangeInner(cmd, timeoutMs)
    }

    private suspend fun exchangeInner(cmd: String, timeoutMs: Long): List<String> {
        drain()
        log('>', cmd)
        transport.write((cmd + "\r").encodeToByteArray())
        val sb = StringBuilder()
        try {
            withTimeout(timeoutMs) {
                while (true) {
                    val chunk = transport.input.receive()
                    sb.append(chunk.decodeToString())
                    if (sb.indexOf(">") >= 0) break
                }
            }
        } catch (e: TimeoutCancellationException) {
            log('!', "timeout: ${sb.toString().trim()}")
            throw ElmTimeoutException(cmd, sb.toString())
        }
        val lines = sb.toString()
            .replace("\u0000", "")
            .substringBefore('>')
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.equals(cmd, ignoreCase = true) || it.replace(" ", "").equals(cmd.replace(" ", ""), true) }
        lines.forEach { log('<', it) }
        return lines
    }

    private fun drain() {
        while (transport.input.tryReceive().isSuccess) { /* discard stale bytes */ }
    }

    private suspend fun at(cmd: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<String> {
        val reply = exchange(cmd, timeoutMs)
        if (reply.any { it == "?" }) throw ElmUnsupportedCommandException(cmd)
        return reply
    }

    /** AT command that is allowed to be unsupported. Returns false if the chip answered '?'. */
    private suspend fun atOptional(cmd: String): Boolean = try {
        at(cmd); true
    } catch (_: ElmUnsupportedCommandException) {
        false
    }

    // ---------------------------------------------------------------- initialisation

    /**
     * Resets the adapter, configures output format and detects the vehicle protocol.
     * @param forcedProtocol use a fixed protocol instead of auto search (faster, and more reliable on some clones)
     */
    suspend fun initialize(forcedProtocol: ElmProtocol = ElmProtocol.AUTO): AdapterInfo = mutex.withLock {
        // Some clones need a few CRs to wake up and drop garbage.
        transport.write("\r".encodeToByteArray())
        delay(200)
        drain()

        val version = try {
            exchange("ATZ", 4000).lastOrNull { it.contains("ELM", true) || it.contains("STN", true) || it.contains("v", true) }
        } catch (_: ElmTimeoutException) {
            // Some adapters don't print a prompt after ATZ until another CR.
            delay(500)
            exchange("ATI", 3000).firstOrNull()
        } ?: "unknown"
        delay(300)

        at("ATE0")
        atOptional("ATL0")
        at("ATS1")   // spaces on: simpler, robust parsing
        at("ATH1")   // headers on: know which module answered
        atOptional("ATAT1") // adaptive timing
        atOptional("ATCAF1")

        val voltage = try { exchange("ATRV", 1500).firstOrNull() } catch (_: ElmException) { null }

        at("ATSP${forcedProtocol.code}")
        // First request triggers the protocol search. 0100 is supported by every OBD2 vehicle.
        val first = exchange("0100", 15000)
        if (first.any { it.contains("UNABLE TO CONNECT", true) }) {
            throw ElmBusException("0100", "UNABLE TO CONNECT — ignition on? correct protocol?")
        }
        ResponseParser.checkErrors("0100", first)

        protocol = ElmProtocol.fromDpn(at("ATDPN").firstOrNull() ?: "")
        obdProtocol = protocol
        activeTarget = null
        addressingDirty = true

        // Probe optional features used for module access.
        supportsCra = atOptional("ATCRA")
        supportsCea = atOptional("ATCEA")

        val clone = version.contains("v2.1") || version.contains("v1.5")
        val result = AdapterInfo(version, protocol, voltage, clone, supportsCra, supportsCea)
        info = result
        result
    }

    // ---------------------------------------------------------------- addressing

    /** Back to standard OBD2 functional addressing (7DF / 18DB33F1). */
    private suspend fun selectObd() {
        if (activeTarget == null && protocol == obdProtocol && !addressingDirty) return
        addressingDirty = true // stays set if anything below fails
        if (protocol != obdProtocol) { at("ATSP${obdProtocol.code}"); protocol = obdProtocol }
        if (protocol.is29Bit) { atOptional("ATCP18"); at("ATSHDB33F1") } else at("ATSH7DF")
        if (supportsCra) atOptional("ATCRA")
        atOptional("ATAR")
        if (supportsCea) atOptional("ATCEA")
        atOptional("ATFCSM0")
        activeTarget = null
        addressingDirty = false
    }

    private suspend fun selectTarget(t: EcuTarget) {
        if (activeTarget == t && !addressingDirty) return
        addressingDirty = true
        val wanted = t.protocol ?: if (t.is29Bit) {
            if (obdProtocol == ElmProtocol.CAN_11_250 || obdProtocol == ElmProtocol.CAN_29_250) ElmProtocol.CAN_29_250 else ElmProtocol.CAN_29_500
        } else {
            if (obdProtocol.isCan && !obdProtocol.is29Bit) obdProtocol
            else if (obdProtocol == ElmProtocol.CAN_29_250) ElmProtocol.CAN_11_250 else ElmProtocol.CAN_11_500
        }
        if (wanted != protocol) { at("ATSP${wanted.code}"); protocol = wanted }

        if (t.is29Bit) {
            atOptional("ATCP${t.tx.substring(0, 2)}")
            at("ATSH${t.tx.substring(2)}")
        } else {
            at("ATSH${t.tx}")
        }
        if (supportsCra) {
            atOptional("ATCRA${t.rx}")
        } else {
            // Filter/mask fallback for adapters without CRA.
            val mask = if (t.is29Bit) "1FFFFFFF" else "7FF"
            atOptional("ATCF${t.rx}"); atOptional("ATCM$mask")
        }
        if (t.extAddr != null) {
            if (!supportsCea) throw ElmUnsupportedCommandException("ATCEA (extended addressing needed for this module)")
            at("ATCEA${Hex.byte(t.extAddr)}")
        } else if (supportsCea) atOptional("ATCEA")
        // Flow control so multi-frame replies from non-standard ids still work.
        if (atOptional("ATFCSH${t.tx}")) {
            atOptional("ATFCSD300000")
            atOptional("ATFCSM1")
        }
        activeTarget = t
        addressingDirty = false
    }

    /** ATST in 4 ms units. Long timeouts are needed for routines that answer 7F xx 78 (response pending). */
    private suspend fun setTimeout(ms: Int) {
        val v = (ms / 4).coerceIn(1, 255)
        if (v == activeTimeout) return
        atOptional("ATST${Hex.byte(v)}")
        activeTimeout = v
    }

    // ---------------------------------------------------------------- requests

    /** Standard OBD2 request (functional addressing). Returns every module's answer. */
    suspend fun obdRequest(hex: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<EcuMessage> = mutex.withLock {
        selectObd()
        setTimeout(200)
        val lines = exchange(hex, timeoutMs)
        if (!ResponseParser.checkErrors(hex, lines)) return@withLock emptyList()
        ResponseParser.parse(lines, protocol)
    }

    /**
     * Physical request to one module (UDS / KWP over ISO-TP). Returns all messages from that module, in order
     * (callers handle 7F xx 78 response-pending sequences).
     */
    suspend fun moduleRequest(
        target: EcuTarget,
        hex: String,
        responseWindowMs: Int = 300,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): List<EcuMessage> = mutex.withLock {
        selectTarget(target)
        setTimeout(responseWindowMs)
        val lines = exchange(hex, timeoutMs.coerceAtLeast(responseWindowMs + 1000L))
        if (!ResponseParser.checkErrors(hex, lines)) return@withLock emptyList()
        ResponseParser.parse(lines, protocol, extAddressed = target.extAddr != null)
            .filter { it.header == target.rx.uppercase() || it.header == "???" }
    }

    /**
     * Passive bus monitor (AT MA). Runs until the calling coroutine is cancelled, delivering raw lines.
     * Optional [filterRx]/[mask] limit what's shown (AT CF / AT CM).
     */
    suspend fun monitor(filterRx: String?, mask: String?, onLine: (String) -> Unit) = mutex.withLock {
        if (filterRx != null && mask != null) { atOptional("ATCF$filterRx"); atOptional("ATCM$mask") }
        activeTarget = null
        addressingDirty = true
        drain()
        log('>', "ATMA")
        transport.write("ATMA\r".encodeToByteArray())
        val pending = StringBuilder()
        try {
            while (true) {
                val chunk = transport.input.receive().decodeToString()
                pending.append(chunk)
                var idx = pending.indexOfAny(charArrayOf('\r', '\n'))
                while (idx >= 0) {
                    val line = pending.substring(0, idx).trim()
                    pending.deleteRange(0, idx + 1)
                    if (line.isNotEmpty() && line != "ATMA") onLine(line)
                    idx = pending.indexOfAny(charArrayOf('\r', '\n'))
                }
                if (pending.indexOf(">") >= 0) { onLine("(monitor stopped by adapter: buffer full?)"); break }
            }
        } finally {
            withContext(NonCancellable) {
                // Any character stops AT MA; wait for the prompt.
                transport.write("\r".encodeToByteArray())
                withTimeoutOrNull(2000) {
                    val sb = StringBuilder()
                    while (sb.indexOf(">") < 0) sb.append(transport.input.receive().decodeToString())
                }
                drain()
                log('<', "(monitor stopped)")
                try { atOptional("ATAR") } catch (_: Exception) {}
            }
        }
    }

    suspend fun close() {
        try { transport.close() } catch (_: Exception) {}
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3000L
    }
}
