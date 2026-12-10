package app.luna.chess.coach.chess

/**
 * String helpers with JavaScript semantics. The desktop FEN reader uses `String.prototype.trim` and the regex `\s`,
 * which both use the ECMAScript WhiteSpace + LineTerminator set (wider than Kotlin's `isWhitespace` for U+FEFF,
 * narrower for U+001C..U+001F).
 */
internal object JsText {
    fun isSpace(c: Char): Boolean = when (c) {
        '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', ' ', ' ', ' ',
        ' ', ' ', ' ', ' ', '　', '﻿' -> true
        else -> c in ' '..' '
    }

    fun trim(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && isSpace(s[start])) start++
        while (end > start && isSpace(s[end - 1])) end--
        return s.substring(start, end)
    }

    /** `text.split(/\s+/)` for a string that has already been trimmed (non-empty). */
    fun splitSpaces(s: String): MutableList<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (isSpace(s[i])) {
                out.add(current.toString()); current.setLength(0)
                while (i < s.length && isSpace(s[i])) i++
            } else {
                current.append(s[i]); i++
            }
        }
        out.add(current.toString())
        return out
    }

    /** `text.replace(/\s+/g, " ")`. */
    fun collapseSpaces(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (isSpace(s[i])) {
                out.append(' ')
                while (i < s.length && isSpace(s[i])) i++
            } else {
                out.append(s[i]); i++
            }
        }
        return out.toString()
    }

    /** `text.replace(/^FEN:\s*\/i, "")`. */
    fun stripFenLabel(s: String): String {
        if (s.length < 4 || !s.regionMatches(0, "FEN:", 0, 4, ignoreCase = true)) return s
        var i = 4
        while (i < s.length && isSpace(s[i])) i++
        return s.substring(i)
    }

    /** JS `toLowerCase` is locale independent; so is `lowercase()` (root locale). */
    fun lower(s: String): String = s.lowercase()
}
