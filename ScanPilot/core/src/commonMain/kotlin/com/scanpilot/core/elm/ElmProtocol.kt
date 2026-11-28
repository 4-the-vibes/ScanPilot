package com.scanpilot.core.elm

/** ELM327 protocol numbers (AT SP n / AT DP N). */
enum class ElmProtocol(val code: Char, val label: String, val isCan: Boolean, val is29Bit: Boolean) {
    AUTO('0', "Automatic", false, false),
    J1850_PWM('1', "SAE J1850 PWM (41.6k)", false, false),
    J1850_VPW('2', "SAE J1850 VPW (10.4k)", false, false),
    ISO_9141_2('3', "ISO 9141-2", false, false),
    KWP_5BAUD('4', "ISO 14230-4 KWP (5 baud init)", false, false),
    KWP_FAST('5', "ISO 14230-4 KWP (fast init)", false, false),
    CAN_11_500('6', "ISO 15765-4 CAN 11-bit 500k", true, false),
    CAN_29_500('7', "ISO 15765-4 CAN 29-bit 500k", true, true),
    CAN_11_250('8', "ISO 15765-4 CAN 11-bit 250k", true, false),
    CAN_29_250('9', "ISO 15765-4 CAN 29-bit 250k", true, true),
    J1939('A', "SAE J1939 CAN 29-bit 250k", true, true),
    USER1('B', "User CAN 1", true, false),
    USER2('C', "User CAN 2", true, false),
    UNKNOWN('?', "Unknown", false, false);

    companion object {
        /** Parses an AT DPN reply such as "A6" or "6". */
        fun fromDpn(reply: String): ElmProtocol {
            val c = reply.trim().removePrefix("A").uppercase().firstOrNull() ?: return UNKNOWN
            return entries.firstOrNull { it.code == c } ?: UNKNOWN
        }

        fun fromCode(code: Char): ElmProtocol = entries.firstOrNull { it.code == code.uppercaseChar() } ?: UNKNOWN
    }
}
