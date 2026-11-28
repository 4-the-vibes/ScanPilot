package com.scanpilot.core.util

/** Small hex / formatting helpers that work in common (non-JVM) Kotlin. */
object Hex {
    private const val DIGITS = "0123456789ABCDEF"

    fun byte(b: Int): String {
        val v = b and 0xFF
        return "${DIGITS[v shr 4]}${DIGITS[v and 0xF]}"
    }

    fun encode(bytes: ByteArray, separator: String = " "): String =
        bytes.joinToString(separator) { byte(it.toInt()) }

    fun encode(bytes: List<Int>, separator: String = " "): String =
        bytes.joinToString(separator) { byte(it) }

    /** Accepts "22 F1 90", "22F190", "0x22,0xF1" etc. */
    fun decode(text: String): ByteArray {
        val clean = text.replace("0x", "", ignoreCase = true)
            .filter { it.isLetterOrDigit() }
        require(clean.length % 2 == 0) { "Odd number of hex digits in '$text'" }
        require(clean.all { isHexChar(it) }) { "Invalid hex in '$text'" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun isHexChar(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    fun isHexToken(s: String): Boolean = s.isNotEmpty() && s.all { isHexChar(it) }

    /** Fixed-width uppercase hex of an int (e.g. word(0x7E0, 3) = "7E0"). */
    fun word(value: Int, digits: Int): String =
        value.toString(16).uppercase().padStart(digits, '0')

    fun long(value: Long, digits: Int): String =
        value.toString(16).uppercase().padStart(digits, '0')
}

fun ByteArray.toHex(separator: String = " "): String = Hex.encode(this, separator)
fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF

/** Format a double with a fixed number of decimals without String.format (not in common). */
fun Double.fmt(decimals: Int): String {
    if (isNaN()) return "—"
    if (isInfinite()) return if (this > 0) "∞" else "-∞"
    if (decimals <= 0) return kotlin.math.round(this).toLong().toString()
    var factor = 1L
    repeat(decimals) { factor *= 10 }
    val negative = this < 0
    val scaled = kotlin.math.round(kotlin.math.abs(this) * factor).toLong()
    val whole = scaled / factor
    val frac = (scaled % factor).toString().padStart(decimals, '0')
    return (if (negative && scaled != 0L) "-" else "") + "$whole.$frac"
}
