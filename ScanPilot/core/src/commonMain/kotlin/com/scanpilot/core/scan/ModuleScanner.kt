package com.scanpilot.core.scan

import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.elm.EcuTarget
import com.scanpilot.core.elm.ElmUnsupportedCommandException
import com.scanpilot.core.profile.Confidence
import com.scanpilot.core.profile.ModuleCategory
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.uds.UdsClient
import com.scanpilot.core.uds.UdsNegativeResponse
import com.scanpilot.core.util.Hex
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class FoundModule(val module: ModuleDef, val identification: Map<String, String>)

enum class ScanRange(val label: String) {
    PROFILE("Known modules for this vehicle"),
    CAN11("All 11-bit addresses (700–7F7)"),
    CAN29("All 29-bit addresses (18DAxxF1)"),
}

/**
 * Finds modules by sending TesterPresent (3E 00) to each candidate address — a read-only request
 * every UDS/KWP module answers (positively or with a negative response). Nothing is changed.
 */
class ModuleScanner(private val elm: Elm327) {

    suspend fun scan(
        range: ScanRange,
        known: List<ModuleDef>,
        progress: (done: Int, total: Int, current: String) -> Unit,
        found: (FoundModule) -> Unit,
    ) {
        val candidates: List<ModuleDef> = when (range) {
            ScanRange.PROFILE -> known
            ScanRange.CAN11 -> (0x700..0x7F7).filter { it != 0x7DF && it !in 0x7E8..0x7EF }.map { tx ->
                known.firstOrNull { it.target.tx.equals(Hex.word(tx, 3), true) } ?: discovered(EcuTarget.fromTx(Hex.word(tx, 3)))
            }
            ScanRange.CAN29 -> (0x00..0xFF).filter { it != 0xF1 && it != 0x33 }.map { a ->
                val tx = "18DA" + Hex.byte(a) + "F1"
                known.firstOrNull { it.target.tx.equals(tx, true) } ?: discovered(EcuTarget.fromTx(tx))
            }
        }
        candidates.forEachIndexed { i, m ->
            currentCoroutineContext().ensureActive()
            progress(i, candidates.size, m.target.label)
            val uds = UdsClient(elm, m.target)
            val alive = try {
                uds.request(byteArrayOf(0x3E, 0x00), 120); true
            } catch (_: UdsNegativeResponse) { true }
            catch (e: ElmUnsupportedCommandException) { throw e }
            catch (_: Exception) { false }
            if (alive) {
                val ident = if (m.dialect == "kwp") emptyMap() else try { uds.identification() } catch (_: Exception) { emptyMap() }
                found(FoundModule(m, ident))
            }
        }
        progress(candidates.size, candidates.size, "done")
    }

    private fun discovered(t: EcuTarget) = ModuleDef(
        id = "scan_" + t.tx.lowercase(),
        name = guessName(t),
        target = t,
        category = ModuleCategory.UNKNOWN,
        dialect = "uds",
        confidence = Confidence.EXPERIMENTAL,
        notes = "Found by address scan",
    )

    private fun guessName(t: EcuTarget): String {
        val tx = t.tx.uppercase()
        return when {
            tx == "7E0" || tx == "18DA10F1" -> "Engine (PCM/ECM)"
            tx == "7E1" || tx == "18DA18F1" || tx == "18DA1EF1" -> "Transmission"
            tx == "7E2" -> "Hybrid / ECU #3"
            else -> "Module ${t.tx}"
        }
    }
}
