package com.scanpilot.core.obd

import com.scanpilot.core.util.Hex

enum class DtcKind(val label: String) { STORED("Stored"), PENDING("Pending"), PERMANENT("Permanent"), MODULE("Module") }

data class Dtc(
    val code: String,
    val kind: DtcKind,
    val source: String,
    /** UDS status byte (ISO 14229 DTCStatusMask), when read from a module with service 19. */
    val udsStatus: Int? = null,
    /** UDS failure type byte (3rd DTC byte), when present. */
    val failureType: Int? = null,
) {
    val description: String get() = DtcDatabase.describe(code)

    val statusText: String? get() = udsStatus?.let { s ->
        buildList {
            if (s and 0x01 != 0) add("test failed")
            if (s and 0x04 != 0) add("pending")
            if (s and 0x08 != 0) add("confirmed")
            if (s and 0x80 != 0) add("warning lamp")
            if (s and 0x10 != 0) add("not completed since clear")
        }.joinToString(", ")
    }

    val displayCode: String get() = if (failureType != null && failureType != 0) "$code-${Hex.byte(failureType)}" else code

    companion object {
        private val LETTERS = charArrayOf('P', 'C', 'B', 'U')

        /** Decodes the two-byte SAE J2012 DTC encoding. Returns null for 0000 padding. */
        fun decode(hi: Int, lo: Int): String? {
            if (hi == 0 && lo == 0) return null
            val letter = LETTERS[(hi shr 6) and 0x03]
            val d1 = (hi shr 4) and 0x03
            val d2 = hi and 0x0F
            return "$letter$d1${Hex.word(d2, 1)}${Hex.byte(lo)}"
        }
    }
}
