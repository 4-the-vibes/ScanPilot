package com.scanpilot.core.formula

/**
 * Tiny expression language for decoding sensor bytes, compatible with the common "Torque-style" notation.
 *
 *   Variables : A B C D E F G H  (data bytes after the request echo), N = number of bytes
 *   Operators : + - * / %  & | ^  << >>  (C-like precedence), parentheses, unary minus
 *   Functions : signed8(x) signed16(x) bit(x, n) min(a, b) max(a, b) abs(x) word(hi, lo)
 *   Literals  : 123, 1.5, 0x1F
 *
 * Example: "(A*256+B)/4" for engine RPM.
 */
class Formula private constructor(val source: String, private val root: Node) {

    fun eval(bytes: ByteArray): Double = root.eval(Ctx(bytes))
    fun eval(bytes: List<Int>): Double = root.eval(Ctx(ByteArray(bytes.size) { bytes[it].toByte() }))

    override fun toString() = source

    companion object {
        fun parse(text: String): Formula = Formula(text, Parser(text).parseAll())
    }

    private class Ctx(val bytes: ByteArray) {
        fun byte(i: Int): Double = if (i < bytes.size) (bytes[i].toInt() and 0xFF).toDouble()
            else throw FormulaException("Formula needs byte ${'A' + i} but only ${bytes.size} bytes were received")
    }

    private sealed interface Node { fun eval(c: Ctx): Double }

    private class Num(val v: Double) : Node { override fun eval(c: Ctx) = v }
    private class Var(val index: Int) : Node { override fun eval(c: Ctx) = c.byte(index) }
    private object Count : Node { override fun eval(c: Ctx) = c.bytes.size.toDouble() }
    private class Neg(val n: Node) : Node { override fun eval(c: Ctx) = -n.eval(c) }
    private class Bin(val op: String, val l: Node, val r: Node) : Node {
        override fun eval(c: Ctx): Double {
            val a = l.eval(c); val b = r.eval(c)
            return when (op) {
                "+" -> a + b
                "-" -> a - b
                "*" -> a * b
                "/" -> if (b == 0.0) Double.NaN else a / b
                "%" -> if (b == 0.0) Double.NaN else a % b
                "&" -> (a.toLong() and b.toLong()).toDouble()
                "|" -> (a.toLong() or b.toLong()).toDouble()
                "^" -> (a.toLong() xor b.toLong()).toDouble()
                "<<" -> (a.toLong() shl b.toInt()).toDouble()
                ">>" -> (a.toLong() shr b.toInt()).toDouble()
                else -> throw FormulaException("bad operator $op")
            }
        }
    }
    private class Call(val name: String, val args: List<Node>) : Node {
        override fun eval(c: Ctx): Double {
            val v = args.map { it.eval(c) }
            fun need(n: Int) { if (v.size != n) throw FormulaException("$name() takes $n argument(s)") }
            return when (name) {
                "signed8" -> { need(1); val x = v[0].toInt() and 0xFF; (if (x >= 0x80) x - 0x100 else x).toDouble() }
                "signed16" -> { need(1); val x = v[0].toInt() and 0xFFFF; (if (x >= 0x8000) x - 0x10000 else x).toDouble() }
                "bit" -> { need(2); ((v[0].toLong() shr v[1].toInt()) and 1L).toDouble() }
                "min" -> { need(2); minOf(v[0], v[1]) }
                "max" -> { need(2); maxOf(v[0], v[1]) }
                "abs" -> { need(1); kotlin.math.abs(v[0]) }
                "word" -> { need(2); v[0] * 256 + v[1] }
                else -> throw FormulaException("Unknown function $name()")
            }
        }
    }

    private class Parser(val s: String) {
        var pos = 0

        fun parseAll(): Node {
            val n = parseOr()
            skipWs()
            if (pos < s.length) throw FormulaException("Unexpected '${s[pos]}' at $pos in '$s'")
            return n
        }

        private fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        private fun peek(op: String): Boolean { skipWs(); return s.startsWith(op, pos) }
        private fun eat(op: String): Boolean { if (peek(op)) { pos += op.length; return true }; return false }

        private fun parseOr(): Node { var l = parseXor(); while (true) { l = if (!peek("||") && eat("|")) Bin("|", l, parseXor()) else return l } }
        private fun parseXor(): Node { var l = parseAnd(); while (true) { l = if (eat("^")) Bin("^", l, parseAnd()) else return l } }
        private fun parseAnd(): Node { var l = parseShift(); while (true) { l = if (!peek("&&") && eat("&")) Bin("&", l, parseShift()) else return l } }
        private fun parseShift(): Node {
            var l = parseAdd()
            while (true) {
                l = when {
                    eat("<<") -> Bin("<<", l, parseAdd())
                    eat(">>") -> Bin(">>", l, parseAdd())
                    else -> return l
                }
            }
        }
        private fun parseAdd(): Node {
            var l = parseMul()
            while (true) {
                l = when {
                    eat("+") -> Bin("+", l, parseMul())
                    eat("-") -> Bin("-", l, parseMul())
                    else -> return l
                }
            }
        }
        private fun parseMul(): Node {
            var l = parseUnary()
            while (true) {
                l = when {
                    eat("*") -> Bin("*", l, parseUnary())
                    eat("/") -> Bin("/", l, parseUnary())
                    eat("%") -> Bin("%", l, parseUnary())
                    else -> return l
                }
            }
        }
        private fun parseUnary(): Node = when {
            eat("-") -> Neg(parseUnary())
            eat("+") -> parseUnary()
            else -> parsePrimary()
        }
        private fun parsePrimary(): Node {
            skipWs()
            if (pos >= s.length) throw FormulaException("Unexpected end of formula '$s'")
            val c = s[pos]
            if (c == '(') {
                pos++
                val n = parseOr()
                if (!eat(")")) throw FormulaException("Missing ')' in '$s'")
                return n
            }
            if (c.isDigit() || c == '.') return parseNumber()
            if (c.isLetter()) {
                val start = pos
                while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
                val name = s.substring(start, pos)
                if (eat("(")) {
                    val args = ArrayList<Node>()
                    if (!eat(")")) {
                        do { args += parseOr() } while (eat(","))
                        if (!eat(")")) throw FormulaException("Missing ')' after $name(")
                    }
                    return Call(name.lowercase(), args)
                }
                if (name == "N") return Count
                if (name.length == 1 && name[0] in 'A'..'Z') return Var(name[0] - 'A')
                throw FormulaException("Unknown variable '$name' in '$s'")
            }
            throw FormulaException("Unexpected '$c' at $pos in '$s'")
        }
        private fun parseNumber(): Node {
            val start = pos
            if (s.startsWith("0x", pos) || s.startsWith("0X", pos)) {
                pos += 2
                while (pos < s.length && (s[pos].isDigit() || s[pos].lowercaseChar() in 'a'..'f')) pos++
                return Num(s.substring(start + 2, pos).toLong(16).toDouble())
            }
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            return Num(s.substring(start, pos).toDoubleOrNull() ?: throw FormulaException("Bad number in '$s'"))
        }
    }
}

class FormulaException(message: String) : Exception(message)
