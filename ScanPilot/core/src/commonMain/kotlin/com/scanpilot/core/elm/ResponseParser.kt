package com.scanpilot.core.elm

import com.scanpilot.core.util.Hex

/** One complete (re-assembled) message from one module. */
class EcuMessage(val header: String, val data: ByteArray) {
    override fun toString(): String = "$header: ${Hex.encode(data)}"
}

/**
 * Parses ELM327 output produced with headers ON (ATH1) and spaces ON (ATS1).
 *
 * CAN frames look like:
 *   11-bit : "7E8 06 41 00 BE 3F A8 13"
 *   29-bit : "18 DA F1 10 06 41 00 BE 3F A8 13"
 * ISO-TP is re-assembled here from the PCI bytes (single / first / consecutive frames), grouped per sender,
 * so several modules answering one functional request are kept apart.
 *
 * Legacy (J1850 / ISO 9141 / KWP) frames: "48 6B 10 41 0C 1A F8 C5" (3 header bytes + data + checksum).
 */
object ResponseParser {

    private val STATUS_PREFIXES = listOf(
        "SEARCHING", "BUS INIT", "OK", "ELM", "STOPPED", "<RX ERROR", "BUFFER FULL",
    )

    private val ERROR_MARKERS = listOf(
        "CAN ERROR", "BUS ERROR", "BUS BUSY", "UNABLE TO CONNECT", "FB ERROR", "DATA ERROR", "LV RESET", "ACT ALERT",
        "ERR",
    )

    /** Throws for fatal replies; returns false if the reply simply had no data. */
    fun checkErrors(command: String, lines: List<String>): Boolean {
        if (lines.any { it.trim() == "?" }) throw ElmUnsupportedCommandException(command)
        val err = lines.firstOrNull { l -> ERROR_MARKERS.any { l.uppercase().contains(it) } && !isFrameLine(l) }
        if (err != null) throw ElmBusException(command, err)
        return lines.none { it.uppercase().contains("NO DATA") }
    }

    private fun isFrameLine(line: String): Boolean {
        val tokens = line.trim().split(' ').filter { it.isNotEmpty() }
        return tokens.size >= 2 && tokens.all { Hex.isHexToken(it) }
    }

    fun parse(
        lines: List<String>,
        protocol: ElmProtocol,
        extAddressed: Boolean = false,
    ): List<EcuMessage> {
        val frameLines = lines.map { it.trim() }
            .filter { l -> l.isNotEmpty() && STATUS_PREFIXES.none { l.uppercase().startsWith(it) } }
            .filter { isFrameLine(it) }
        return if (protocol.isCan || protocol == ElmProtocol.UNKNOWN && frameLines.firstOrNull()?.split(' ')?.first()?.length == 3) {
            parseCan(frameLines, protocol, extAddressed)
        } else {
            parseLegacy(frameLines)
        }
    }

    private class Partial(val header: String, val expected: Int) {
        val bytes = ArrayList<Byte>()
    }

    private fun parseCan(lines: List<String>, protocol: ElmProtocol, extAddressed: Boolean): List<EcuMessage> {
        val out = ArrayList<EcuMessage>()
        val partials = LinkedHashMap<String, Partial>()

        for (line in lines) {
            val tokens = line.split(' ').filter { it.isNotEmpty() }
            val header: String
            var bytes: List<Int>
            if (tokens[0].length == 3) {
                header = tokens[0].uppercase()
                bytes = tokens.drop(1).map { it.toInt(16) }
            } else if (tokens.size >= 5 && tokens.take(4).all { it.length == 2 } && (protocol.is29Bit || protocol == ElmProtocol.UNKNOWN)) {
                header = tokens.take(4).joinToString("").uppercase()
                bytes = tokens.drop(4).map { it.toInt(16) }
            } else {
                // Headers seem off: treat as anonymous single module.
                header = "???"
                bytes = tokens.map { it.toInt(16) }
            }
            if (extAddressed && bytes.isNotEmpty()) bytes = bytes.drop(1)
            if (bytes.isEmpty()) continue

            val pci = bytes[0]
            when (pci shr 4) {
                0x0 -> {
                    val len = pci and 0x0F
                    if (len == 0 || len > bytes.size - 1) continue
                    out += EcuMessage(header, bytes.subList(1, 1 + len).map { it.toByte() }.toByteArray())
                }
                0x1 -> {
                    if (bytes.size < 2) continue
                    val len = ((pci and 0x0F) shl 8) or bytes[1]
                    val p = Partial(header, len)
                    bytes.drop(2).forEach { p.bytes += it.toByte() }
                    partials[header] = p
                }
                0x2 -> {
                    val p = partials[header] ?: continue
                    bytes.drop(1).forEach { p.bytes += it.toByte() }
                    if (p.bytes.size >= p.expected) {
                        out += EcuMessage(header, p.bytes.take(p.expected).toByteArray())
                        partials.remove(header)
                    }
                }
                0x3 -> Unit // flow control from someone else
                else -> Unit
            }
        }
        // Incomplete multi-frame messages (e.g. BUFFER FULL): hand back what we have.
        partials.values.forEach { out += EcuMessage(it.header, it.bytes.toByteArray()) }
        return out
    }

    private fun parseLegacy(lines: List<String>): List<EcuMessage> =
        lines.mapNotNull { line ->
            val b = line.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16) }
            if (b.size < 5) return@mapNotNull null
            val header = Hex.encode(b.take(3), "")
            EcuMessage(header, b.subList(3, b.size - 1).map { it.toByte() }.toByteArray())
        }
}
