package app.luna.chess.coach.json

import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Move
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** A :coach value with a desktop JSON shape. [toJson] returns maps (in the desktop's key order), lists and scalars. */
interface JsonEncodable {
    fun toJson(): Map<String, Any?>
}

/**
 * The JSON the desktop produces with `JSON.stringify`, so values that the desktop compares or hashes as JSON text
 * (fact ranking, cache keys) come out byte-identical. Keys keep the desktop's construction order.
 */
object JsJson {
    /** Converts :coach values to plain maps, lists and scalars. Absent optional fields are omitted, as in JS. */
    fun encode(value: Any?): Any? = when (value) {
        null, is String, is Boolean, is Number -> value
        is Color -> value.code
        is JsonEncodable -> value.toJson().mapValues { encode(it.value) }
        is Move -> linkedMapOf<String, Any?>("uci" to value.uci, "san" to value.san, "from" to value.from, "to" to value.to, "flags" to value.flags).apply {
            if (value.captured != null) put("captured", value.captured)
            if (value.promotion != null) put("promotion", value.promotion)
        }
        is Score -> linkedMapOf<String, Any?>("cp" to value.cp, "mate" to value.mate, "winPct" to value.winPct).apply {
            if (value.wdl != null) put("wdl", value.wdl)
        }
        is Line -> linkedMapOf("rank" to value.rank, "move" to encode(value.move), "score" to encode(value.score), "depth" to value.depth,
            "pvUci" to value.pvUci, "pvSan" to value.pvSan)
        is AnalysisResult -> linkedMapOf("fen" to value.fen, "depth" to value.depth, "multipv" to value.multipv, "engine" to value.engine,
            "terminal" to value.terminal, "winner" to value.winner?.code, "score" to encode(value.score), "lines" to value.lines.map(::encode))
        is ProbeResult -> linkedMapOf<String, Any?>("kind" to value.kind).apply {
            if (value.skipped != null) put("skipped", value.skipped)
            if (value.fen != null) put("fen", value.fen)
            if (value.threatMove != null) put("threatMove", encode(value.threatMove))
            if (value.pvUci != null) put("pvUci", value.pvUci)
            if (value.pvSan != null) put("pvSan", value.pvSan)
            if (value.swingPct != null) put("swingPct", value.swingPct)
            put("real", value.real)
        }
        is Probes -> linkedMapOf("threatBefore" to encode(value.threatBefore), "threatAfter" to encode(value.threatAfter))
        is Map<*, *> -> LinkedHashMap<String, Any?>().apply { for ((k, v) in value) put(if (k is Color) k.code else k.toString(), encode(v)) }
        is Iterable<*> -> value.map(::encode)
        is Array<*> -> value.map(::encode)
        else -> throw IllegalArgumentException("No JSON shape for ${value::class.java.name}")
    }

    /** `JSON.stringify(value)` without whitespace. */
    fun stringify(value: Any?): String = StringBuilder().also { write(encode(value), it) }.toString()

    private fun write(value: Any?, out: StringBuilder) {
        when (value) {
            null -> out.append("null")
            is String -> writeString(value, out)
            is Boolean -> out.append(value)
            is Number -> out.append(number(value))
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(k.toString(), out); out.append(':'); write(v, out)
                }
                out.append('}')
            }
            is List<*> -> {
                out.append('[')
                value.forEachIndexed { i, v -> if (i > 0) out.append(','); write(v, out) }
                out.append(']')
            }
            else -> throw IllegalArgumentException("Not a plain JSON value: ${value::class.java.name}")
        }
    }

    private fun writeString(s: String, out: StringBuilder) {
        out.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c.code < 0x20 -> out.append("\\u%04x".format(c.code))
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { out.append(c).append(s[i + 1]); i++ }
                Character.isSurrogate(c) -> out.append("\\u%04x".format(c.code))
                else -> out.append(c)
            }
            i++
        }
        out.append('"')
    }

    /** JS `Number.prototype.toString()` (and `JSON.stringify`, which writes non-finite numbers as null). */
    fun number(n: Number): String {
        if (n is Int || n is Long || n is Short || n is Byte) return n.toString()
        val d = n.toDouble()
        if (d.isNaN() || d.isInfinite()) return "null"
        if (d == 0.0) return "0"
        if (d == Math.rint(d) && Math.abs(d) < 1e21) return BigDecimal(d).toPlainString()
        // Shortest digits that round-trip (JS Number::toString); JDK 17's Double.toString is not always shortest.
        val exact = BigDecimal(Math.abs(d))
        var rounded = exact
        for (precision in 1..17) {
            rounded = exact.round(MathContext(precision, RoundingMode.HALF_EVEN))
            if (rounded.toDouble() == Math.abs(d)) break
        }
        rounded = rounded.stripTrailingZeros()
        val digits = rounded.unscaledValue().toString()
        val point = digits.length - rounded.scale() // value = 0.digits * 10^point
        val k = digits.length
        val sign = if (d < 0) "-" else ""
        val body = when {
            point in k..21 -> digits + "0".repeat(point - k)
            point in 1..21 -> digits.substring(0, point) + "." + digits.substring(point)
            point in -5..0 -> "0." + "0".repeat(-point) + digits
            else -> {
                val e = point - 1
                (if (k == 1) digits else "${digits[0]}." + digits.substring(1)) + "e" + (if (e >= 0) "+" else "-") + Math.abs(e)
            }
        }
        return sign + body
    }

    // --- String.prototype.localeCompare (ICU root collation, as Bun/JSC uses it) ------------------------------

    /**
     * Primary order of printable ASCII under the root collation, case-insensitive (checked against Bun's
     * `localeCompare`). Characters outside it sort after the letters by code point.
     */
    private const val PRIMARY_ORDER = " _-,;:!?.'\"()[]{}@*/\\&#%`^+<=>|~$0123456789abcdefghijklmnopqrstuvwxyz"

    private fun primary(c: Char): Int {
        val i = PRIMARY_ORDER.indexOf(c.lowercaseChar())
        return when {
            c.code < 0x20 -> c.code - 0x20 // controls before the space
            i >= 0 && c.code < 0x80 -> i
            else -> 1000 + c.code
        }
    }

    /** `a.localeCompare(b)` for the ASCII keys the desktop sorts: primary weights, then lower case before upper. */
    fun localeCompare(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        for (i in 0 until n) {
            val d = primary(a[i]) - primary(b[i])
            if (d != 0) return Integer.signum(d)
        }
        if (a.length != b.length) return Integer.signum(a.length - b.length)
        for (i in 0 until n) {
            val upperA = a[i] != a[i].lowercaseChar()
            val upperB = b[i] != b[i].lowercaseChar()
            if (upperA != upperB) return if (upperA) 1 else -1
        }
        return 0
    }
}
