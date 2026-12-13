package no.mcdowall.hexswipe

import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.pow

/**
 * Tiny calculator for "=sum" typed in any text field.
 * Handles + - * / × ÷ ^ %, brackets, and decimal comma or point.
 */
object Calculator {
    private const val ALLOWED = "0123456789+-*/×÷^%().,· "

    /** If the text before the cursor ends with "=<sum>", returns (that whole "=<sum>", result). */
    fun find(before: String): Pair<String, String>? {
        val eq = before.lastIndexOf('=')
        if (eq < 0 || before.length - eq > 60) return null
        if (eq > 0 && !before[eq - 1].isWhitespace()) return null
        val expr = before.substring(eq + 1)
        if (expr.isBlank() || expr.any { it !in ALLOWED } || expr.none { it.isDigit() }) return null
        if (expr.none { it in "+-*/×÷^%·" }) return null          // just "=12": nothing to work out
        val value = evaluate(expr) ?: return null
        val comma = expr.contains(',') && !expr.contains('.')
        return before.substring(eq) to format(value, comma)
    }

    fun evaluate(expr: String): Double? = try {
        val p = Parser(expr.replace(" ", "").replace(',', '.'))
        val v = p.sum()
        if (p.pos != p.s.length || v.isNaN() || v.isInfinite()) null else v
    } catch (_: Exception) { null }

    fun format(v: Double, comma: Boolean): String {
        val bd = BigDecimal(v).round(MathContext(10)).stripTrailingZeros()
        var s = if (bd.scale() <= 0) bd.toBigInteger().toString() else bd.toPlainString()
        if (comma) s = s.replace('.', ',')
        return s
    }

    private class Parser(val s: String) {
        var pos = 0
        private fun peek() = if (pos < s.length) s[pos] else '\u0000'

        fun sum(): Double {
            var v = product()
            while (true) v = when (peek()) {
                '+' -> { pos++; v + product() }
                '-' -> { pos++; v - product() }
                else -> return v
            }
        }

        fun product(): Double {
            var v = power()
            while (true) v = when (peek()) {
                '*', '×', '·' -> { pos++; v * power() }
                '/', '÷' -> { pos++; v / power() }
                else -> return v
            }
        }

        fun power(): Double {
            val base = unary()
            return if (peek() == '^') { pos++; base.pow(power()) } else base
        }

        fun unary(): Double = when (peek()) {
            '-' -> { pos++; -unary() }
            '+' -> { pos++; unary() }
            else -> percent()
        }

        fun percent(): Double {
            var v = atom()
            while (peek() == '%') { pos++; v /= 100.0 }
            return v
        }

        fun atom(): Double {
            if (peek() == '(') {
                pos++
                val v = sum()
                if (peek() == ')') pos++          // a missing ")" at the end is fine
                return v
            }
            val start = pos
            while (peek().isDigit() || peek() == '.') pos++
            if (start == pos) throw IllegalArgumentException("number expected")
            return s.substring(start, pos).toDouble()
        }
    }
}
