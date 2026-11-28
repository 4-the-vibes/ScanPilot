package com.scanpilot.core.elm

import com.scanpilot.core.util.Hex

/**
 * Physical address of one module on the CAN bus.
 *
 * @param tx  request CAN id, "7E0" (11-bit) or "18DA10F1" (29-bit)
 * @param rx  response CAN id, "7E8" or "18DAF110"
 * @param extAddr   ISO-TP extended address byte placed before the PCI on requests (e.g. Toyota body ECUs), or null
 * @param protocol  bus to use for this module; null = whatever protocol the OBD connection detected
 */
data class EcuTarget(
    val tx: String,
    val rx: String,
    val extAddr: Int? = null,
    val protocol: ElmProtocol? = null,
) {
    init {
        require(tx.length == 3 || tx.length == 8) { "tx must be 3 (11-bit) or 8 (29-bit) hex digits: $tx" }
        require(rx.length == 3 || rx.length == 8) { "rx must be 3 (11-bit) or 8 (29-bit) hex digits: $rx" }
        require(Hex.isHexToken(tx) && Hex.isHexToken(rx)) { "tx/rx must be hex" }
    }

    val is29Bit: Boolean get() = tx.length == 8

    val label: String get() = buildString {
        append(tx.uppercase()); append("→"); append(rx.uppercase())
        if (extAddr != null) append(" ext ${Hex.byte(extAddr)}")
    }

    companion object {
        /** Default physical request/response pair derived from a tx id (11-bit: +8, 29-bit: swap last two bytes). */
        fun fromTx(tx: String, extAddr: Int? = null, protocol: ElmProtocol? = null): EcuTarget {
            val t = tx.uppercase()
            val rx = if (t.length == 3) {
                Hex.word(t.toInt(16) + 8, 3)
            } else {
                // 18 DA TT SS -> 18 DA SS TT
                t.substring(0, 4) + t.substring(6, 8) + t.substring(4, 6)
            }
            return EcuTarget(t, rx, extAddr, protocol)
        }

        val OBD_FUNCTIONAL_11 = EcuTarget("7DF", "7E8")
        val OBD_FUNCTIONAL_29 = EcuTarget("18DB33F1", "18DAF110")
    }
}
