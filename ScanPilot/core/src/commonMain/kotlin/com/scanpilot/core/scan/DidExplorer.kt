package com.scanpilot.core.scan

import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.uds.UdsClient
import com.scanpilot.core.uds.UdsNegativeResponse
import com.scanpilot.core.uds.UdsNoResponse
import com.scanpilot.core.util.Hex
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Identifier -> data bytes as read from one module. Keys are the full read request, e.g. "22F190" or "2101". */
class DidSnapshot(val label: String, val module: ModuleDef, val values: Map<String, ByteArray>)

data class DidChange(val request: String, val before: ByteArray?, val after: ByteArray?) {
    /** Byte indexes that differ, with the bit mask of changed bits. */
    val changedBytes: List<Pair<Int, Int>> get() {
        val a = before ?: return emptyList(); val b = after ?: return emptyList()
        return (0 until minOf(a.size, b.size)).mapNotNull { i ->
            val diff = (a[i].toInt() xor b[i].toInt()) and 0xFF
            if (diff != 0) i to diff else null
        }
    }
}

/**
 * Read-only discovery of coding locations:
 *  1. snapshot the identifiers of a body module,
 *  2. change one setting using the car's own settings menu (e.g. Honda: Settings → Vehicle → Door/Window setup),
 *  3. snapshot again and diff. The DID + byte + bit mask that changed is where that setting lives,
 *     and can be saved as a coding feature (advanced mode).
 *
 * Only read services (22 / 21) are used.
 */
class DidExplorer(private val elm: Elm327) {

    suspend fun snapshot(
        module: ModuleDef,
        label: String,
        kwp: Boolean,
        ranges: List<IntRange>,
        extendedSession: Boolean,
        progress: (done: Int, total: Int) -> Unit,
    ): DidSnapshot {
        val uds = UdsClient(elm, module.target)
        val ids = ranges.flatMap { it.toList() }
        val out = LinkedHashMap<String, ByteArray>()
        if (extendedSession) runCatching { uds.session(0x03) }
        try {
            ids.forEachIndexed { i, id ->
                currentCoroutineContext().ensureActive()
                if (i % 8 == 0) progress(i, ids.size)
                if (extendedSession && i % 20 == 19) uds.testerPresent()
                val req = if (kwp) byteArrayOf(0x21, id.toByte()) else byteArrayOf(0x22, (id shr 8).toByte(), id.toByte())
                try {
                    val r = uds.request(req, 120)
                    out[Hex.encode(req, "")] = r.copyOfRange(req.size, r.size)
                } catch (_: UdsNegativeResponse) {
                } catch (_: UdsNoResponse) {
                }
            }
        } finally {
            if (extendedSession) withContext(NonCancellable) { runCatching { uds.session(0x01) } }
        }
        progress(ids.size, ids.size)
        return DidSnapshot(label, module, out)
    }

    companion object {
        fun diff(a: DidSnapshot, b: DidSnapshot): List<DidChange> {
            val keys = (a.values.keys + b.values.keys).sorted()
            return keys.mapNotNull { k ->
                val x = a.values[k]; val y = b.values[k]
                if (x != null && y != null && x.contentEquals(y)) null else DidChange(k, x, y)
            }
        }

        /** Commonly used DID ranges for body/comfort settings. Full 0000–FFFF scans take hours on an ELM327. */
        val UDS_PRESETS: Map<String, List<IntRange>> = linkedMapOf(
            "Identification (F180–F19F)" to listOf(0xF180..0xF19F),
            "Low range (0100–01FF)" to listOf(0x0100..0x01FF),
            "Config 0x1000–0x10FF" to listOf(0x1000..0x10FF),
            "Config 0x2000–0x20FF" to listOf(0x2000..0x20FF),
            "Config 0xD000–0xD0FF" to listOf(0xD000..0xD0FF),
            "Vehicle-manufacturer 0xF100–0xF17F" to listOf(0xF100..0xF17F),
            "Supplier 0xFD00–0xFDFF" to listOf(0xFD00..0xFDFF),
        )
        val KWP_PRESET: List<IntRange> = listOf(0x01..0xFE)
    }
}
