package app.luna.chess.data.json

import java.math.BigDecimal

/**
 * The JSON the desktop keeps in its `*_json` columns, without a library (the platform `org.json` is a stub
 * in host tests). Values are `null`, [Boolean], [Long]/[Int]/[Double], [String], [List] and [Map] with
 * [String] keys; maps keep insertion order. [write] follows `JSON.stringify`: the same escapes, integral
 * doubles without a fraction, non-finite numbers as `null`.
 */
object Json {
    fun write(value: Any?): String = StringBuilder().also { append(it, value) }.toString()

    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skipSpace()
        val value = reader.value()
        reader.skipSpace()
        if (!reader.atEnd()) reader.fail("Unexpected trailing text")
        return value
    }

    /** [parse] that returns null for damaged text, for caches that discard bad rows as the desktop does. */
    fun parseOrNull(text: String): Any? = try { parse(text) } catch (_: JsonException) { null }

    private fun append(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(value)
            is Int, is Long, is Short, is Byte -> sb.append(value)
            is Double -> sb.append(number(value))
            is Float -> sb.append(number(value.toDouble()))
            is String -> string(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    string(sb, k as? String ?: throw IllegalArgumentException("JSON keys must be strings: $k"))
                    sb.append(':')
                    append(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (v in value) { if (!first) sb.append(','); first = false; append(sb, v) }
                sb.append(']')
            }
            is Enum<*> -> string(sb, value.name)
            else -> throw IllegalArgumentException("Not a JSON value: ${value::class.java.name}")
        }
    }

    /** `Number.prototype.toString` for the values we store: integers plainly, others shortest with a JS exponent. */
    internal fun number(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return "null"
        if (d == 0.0) return "0"
        if (d == Math.rint(d) && Math.abs(d) < 1e21) return BigDecimal(d).toPlainString()
        val abs = Math.abs(d)
        if (abs >= 1e-6 && abs < 1e21) return BigDecimal(d.toString()).stripTrailingZeros().toPlainString()
        val s = d.toString() // e.g. 1.0E-7
        val e = s.indexOf('E')
        if (e < 0) return s
        val mantissa = s.substring(0, e).removeSuffix(".0")
        val exp = s.substring(e + 1)
        return mantissa + "e" + if (exp.startsWith("-")) exp else "+$exp"
    }

    private fun string(sb: StringBuilder, s: String) {
        sb.append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append("\\u").append(hex4(c))
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                    sb.append(c).append(s[i + 1]); i++
                }
                Character.isSurrogate(c) -> sb.append("\\u").append(hex4(c)) // a lone surrogate, as ES2019 writes it
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
    }

    private fun hex4(c: Char) = Integer.toHexString(c.code).padStart(4, '0')

    private class Reader(val text: String) {
        var i = 0
        fun atEnd() = i >= text.length
        fun fail(message: String): Nothing = throw JsonException("$message at $i")
        fun skipSpace() { while (i < text.length && text[i] in " \t\n\r") i++ }

        fun value(): Any? {
            if (atEnd()) fail("Unexpected end")
            return when (val c = text[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') num() else fail("Unexpected '$c'")
            }
        }

        fun literal(word: String, value: Any?): Any? {
            if (!text.startsWith(word, i)) fail("Expected $word")
            i += word.length
            return value
        }

        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++; skipSpace()
            if (i < text.length && text[i] == '}') { i++; return out }
            while (true) {
                skipSpace()
                if (atEnd() || text[i] != '"') fail("Expected a key")
                val key = str()
                skipSpace()
                if (atEnd() || text[i] != ':') fail("Expected ':'")
                i++; skipSpace()
                out[key] = value()
                skipSpace()
                if (atEnd()) fail("Unclosed object")
                when (text[i]) { ',' -> i++; '}' -> { i++; return out }; else -> fail("Expected ',' or '}'") }
            }
        }

        fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            i++; skipSpace()
            if (i < text.length && text[i] == ']') { i++; return out }
            while (true) {
                skipSpace()
                out += value()
                skipSpace()
                if (atEnd()) fail("Unclosed array")
                when (text[i]) { ',' -> i++; ']' -> { i++; return out }; else -> fail("Expected ',' or ']'") }
            }
        }

        fun str(): String {
            val sb = StringBuilder()
            i++
            while (true) {
                if (atEnd()) fail("Unclosed string")
                val c = text[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (atEnd()) fail("Bad escape")
                        when (val e = text[i++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > text.length) fail("Bad unicode escape")
                                sb.append(text.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: fail("Bad unicode escape"))
                                i += 4
                            }
                            else -> fail("Bad escape '\\$e'")
                        }
                    }
                    c < ' ' -> fail("Control character in string")
                    else -> sb.append(c)
                }
            }
        }

        fun num(): Any {
            val start = i
            if (text[i] == '-') i++
            while (i < text.length && text[i] in "0123456789.eE+-") i++
            val raw = text.substring(start, i)
            if (raw.none { it == '.' || it == 'e' || it == 'E' }) raw.toLongOrNull()?.let { return it }
            return raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fail("Bad number '$raw'")
        }
    }
}

class JsonException(message: String) : IllegalArgumentException(message)

/** Typed reads over parsed JSON; a missing or mistyped field is a [JsonException]. */
@Suppress("UNCHECKED_CAST")
internal fun Any?.obj(): Map<String, Any?> = this as? Map<String, Any?> ?: throw JsonException("Expected an object")
@Suppress("UNCHECKED_CAST")
internal fun Any?.list(): List<Any?> = this as? List<Any?> ?: throw JsonException("Expected an array")
internal fun Map<String, Any?>.str(key: String): String = this[key] as? String ?: throw JsonException("Expected string '$key'")
internal fun Map<String, Any?>.strOrNull(key: String): String? = this[key] as? String
internal fun Map<String, Any?>.int(key: String): Int = (this[key] as? Number)?.toInt() ?: throw JsonException("Expected number '$key'")
internal fun Map<String, Any?>.intOrNull(key: String): Int? = (this[key] as? Number)?.toInt()
internal fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
