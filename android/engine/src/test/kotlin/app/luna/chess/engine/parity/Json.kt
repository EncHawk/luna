package app.luna.chess.engine.parity

import java.io.File

/**
 * Minimal JSON reader for the parity fixtures (objects become LinkedHashMap, arrays List, numbers Double,
 * plus String, Boolean and null). Test-only, so :coach needs no serialization dependency yet.
 */
object Json {
    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val value = p.value()
        p.ws()
        check(p.pos == text.length) { "Trailing data at ${p.pos}" }
        return value
    }

    private class Parser(val s: String) {
        var pos = 0

        fun ws() { while (pos < s.length && s[pos] in " \t\r\n") pos++ }

        fun value(): Any? = when (val c = s[pos]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c in '0'..'9') num() else error("Unexpected '$c' at $pos")
        }

        fun literal(word: String, v: Any?): Any? {
            check(s.startsWith(word, pos)) { "Bad literal at $pos" }
            pos += word.length
            return v
        }

        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            pos++; ws()
            if (s[pos] == '}') { pos++; return out }
            while (true) {
                ws(); val key = str(); ws()
                check(s[pos] == ':') { "Expected ':' at $pos" }
                pos++; ws()
                out[key] = value(); ws()
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> return out
                    else -> error("Expected ',' or '}' at ${pos - 1}")
                }
            }
        }

        fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            pos++; ws()
            if (s[pos] == ']') { pos++; return out }
            while (true) {
                ws(); out.add(value()); ws()
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> return out
                    else -> error("Expected ',' or ']' at ${pos - 1}")
                }
            }
        }

        fun str(): String {
            check(s[pos] == '"') { "Expected string at $pos" }
            pos++
            val sb = StringBuilder()
            while (true) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> when (val e = s[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> { sb.append(s.substring(pos, pos + 4).toInt(16).toChar()); pos += 4 }
                        else -> error("Bad escape \\$e")
                    }
                    else -> sb.append(c)
                }
            }
        }

        fun num(): Double {
            val start = pos
            while (pos < s.length && (s[pos] in "+-.eE" || s[pos] in '0'..'9')) pos++
            return s.substring(start, pos).toDouble()
        }
    }
}

@Suppress("UNCHECKED_CAST")
object Fixtures {
    val dir: File = File(System.getProperty("luna.parity.dir") ?: "../parity")

    fun load(name: String): Map<String, Any?> {
        val file = File(dir, name)
        check(file.isFile) { "Missing parity fixture ${file.absolutePath} (set -Dluna.parity.dir)" }
        return Json.parse(file.readText()) as Map<String, Any?>
    }

    fun obj(v: Any?): Map<String, Any?> = v as Map<String, Any?>
    fun list(v: Any?): List<Any?> = v as List<Any?>
}

/** Deep equality for JSON-like values: maps ignore key order, numbers compare within 1e-9. Returns a diff or null. */
object Canonical {
    fun diff(expected: Any?, actual: Any?, path: String = "$"): String? {
        if (expected is Number && actual is Number) {
            return if (Math.abs(expected.toDouble() - actual.toDouble()) <= 1e-9) null else "$path: expected $expected, got $actual"
        }
        if (expected is Map<*, *> && actual is Map<*, *>) {
            val keys = expected.keys + actual.keys
            for (k in keys.map { it.toString() }.sorted()) {
                if (!expected.containsKey(k)) return "$path.$k: unexpected key (value ${actual[k]})"
                if (!actual.containsKey(k)) return "$path.$k: missing key (expected ${expected[k]})"
                diff(expected[k], actual[k], "$path.$k")?.let { return it }
            }
            return null
        }
        if (expected is List<*> && actual is List<*>) {
            for (i in 0 until minOf(expected.size, actual.size)) diff(expected[i], actual[i], "$path[$i]")?.let { return it }
            return if (expected.size == actual.size) null else "$path: expected ${expected.size} items, got ${actual.size}"
        }
        return if (expected == actual) null else "$path: expected $expected, got $actual"
    }
}

/** Collects mismatches across many fixture rows and fails once with the first few. */
class Mismatches(private val label: String) {
    private val items = ArrayList<String>()
    var checked = 0
        private set

    fun check(context: String, expected: Any?, actual: Any?) {
        checked++
        Canonical.diff(expected, actual)?.let { items.add("$context -> $it") }
    }

    fun fail(context: String, message: String) { checked++; items.add("$context -> $message") }

    fun assertNone() {
        if (items.isNotEmpty()) {
            throw AssertionError("$label: ${items.size} of $checked checks differ from the desktop fixtures:\n" +
                items.take(25).joinToString("\n"))
        }
        if (checked == 0) throw AssertionError("$label: no fixture rows were checked")
    }
}
