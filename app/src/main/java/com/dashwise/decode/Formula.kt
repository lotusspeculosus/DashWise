package com.dashwise.decode

/**
 * Small expression language for DID decodings, same letters as the OBD standard:
 * A = first data byte after the DID, B = second, …
 *
 *   A-40   (A*256+B)/4   A*100/255   s8(A)   s16(A,B)/10   bit(C,3)
 *
 * Operators + - * / and parentheses; functions s8 (signed byte), s16 (signed 16-bit),
 * u16 (unsigned 16-bit, same as A*256+B), bit (single bit, 0 or 1).
 */
class Formula private constructor(val text: String, private val root: Node, val maxByteIndex: Int) {

    /** Null when the reply is too short for this formula or the result is not finite. */
    fun eval(bytes: IntArray): Double? {
        if (maxByteIndex >= bytes.size) return null
        return root.eval(bytes).takeIf { it.isFinite() }
    }

    override fun toString() = text

    private sealed interface Node {
        fun eval(b: IntArray): Double
    }

    private class Num(val v: Double) : Node {
        override fun eval(b: IntArray) = v
    }

    private class ByteRef(val index: Int) : Node {
        override fun eval(b: IntArray) = b[index].toDouble()
    }

    private class Neg(val x: Node) : Node {
        override fun eval(b: IntArray) = -x.eval(b)
    }

    private class Bin(val op: Char, val l: Node, val r: Node) : Node {
        override fun eval(b: IntArray): Double {
            val x = l.eval(b)
            val y = r.eval(b)
            return when (op) {
                '+' -> x + y
                '-' -> x - y
                '*' -> x * y
                '/' -> x / y
                else -> error("op $op")
            }
        }
    }

    private class Call(val name: String, val args: List<Node>) : Node {
        override fun eval(b: IntArray): Double {
            val a = args.map { it.eval(b) }
            return when (name) {
                "s8" -> a[0].toInt().let { if (it >= 128) it - 256 else it }.toDouble()
                "s16" -> (a[0].toInt() * 256 + a[1].toInt()).let { if (it >= 32768) it - 65536 else it }.toDouble()
                "u16" -> a[0] * 256 + a[1]
                "bit" -> ((a[0].toInt() shr a[1].toInt()) and 1).toDouble()
                else -> error("function $name")
            }
        }
    }

    private class Parser(val s: String) {
        private val END = '\u0000'
        var pos = 0
        var maxIndex = -1

        fun parseAll(): Node {
            val n = expr()
            skipWs()
            if (pos != s.length) fail("unexpected '${s[pos]}'")
            return n
        }

        private fun fail(msg: String): Nothing = throw IllegalArgumentException("$msg at position ${pos + 1}")

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        /** Next non-blank character, or '\u0000' at the end. */
        private fun peek(): Char {
            skipWs()
            return s.getOrNull(pos) ?: END
        }

        private fun expr(): Node {
            var left = term()
            while (true) {
                val c = peek()
                if (c == '+' || c == '-') {
                    pos++
                    left = Bin(c, left, term())
                } else return left
            }
        }

        private fun term(): Node {
            var left = unary()
            while (true) {
                val c = peek()
                if (c == '*' || c == '/') {
                    pos++
                    left = Bin(c, left, unary())
                } else return left
            }
        }

        private fun unary(): Node {
            if (peek() == '-') {
                pos++
                return Neg(unary())
            }
            return primary()
        }

        private fun primary(): Node {
            val c = peek()
            if (c == END) fail("unexpected end")
            when {
                c == '(' -> {
                    pos++
                    val n = expr()
                    if (peek() != ')') fail("missing ')'")
                    pos++
                    return n
                }
                c.isDigit() || c == '.' -> {
                    val start = pos
                    while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                    return Num(s.substring(start, pos).toDoubleOrNull() ?: fail("bad number"))
                }
                c.isLetter() -> {
                    val start = pos
                    while (pos < s.length && s[pos].isLetterOrDigit()) pos++
                    val word = s.substring(start, pos)
                    if (peek() == '(') {
                        pos++
                        val name = word.lowercase()
                        val arity = when (name) {
                            "s8" -> 1
                            "s16", "u16", "bit" -> 2
                            else -> fail("unknown function '$word'")
                        }
                        val args = mutableListOf(expr())
                        while (peek() == ',') {
                            pos++
                            args.add(expr())
                        }
                        if (peek() != ')') fail("missing ')'")
                        pos++
                        if (args.size != arity) fail("$name takes $arity argument(s)")
                        return Call(name, args)
                    }
                    if (word.length != 1) fail("unknown name '$word' (use A, B, C …)")
                    val index = word.uppercase()[0] - 'A'
                    maxIndex = maxOf(maxIndex, index)
                    return ByteRef(index)
                }
                else -> fail("unexpected '$c'")
            }
        }
    }

    companion object {
        fun parse(text: String): Formula {
            val p = Parser(text)
            val root = p.parseAll()
            return Formula(text.trim(), root, p.maxIndex)
        }

        fun tryParse(text: String): Formula? = try {
            parse(text)
        } catch (e: IllegalArgumentException) {
            null
        }

        /** Letter for byte [index]: 0 → A. */
        fun letter(index: Int): String = ('A' + index).toString()
    }
}
