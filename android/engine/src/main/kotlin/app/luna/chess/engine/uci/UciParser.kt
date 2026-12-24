package app.luna.chess.engine.uci

import app.luna.chess.coach.LunaError

/** Port of server/engine/uci-parser.ts and the UCI records in shared/types.ts. */

/** `{ cp }` or `{ mate }`: exactly one is set. */
data class UciScore(val cp: Int? = null, val mate: Int? = null) {
    init {
        require((cp == null) != (mate == null)) { "UciScore needs exactly one of cp or mate" }
    }
}

data class InfoRecord(
    val depth: Int,
    val seldepth: Int? = null,
    val multipv: Int = 1,
    val score: UciScore,
    /** `lowerbound` or `upperbound`. */
    val bound: String? = null,
    /** Win/draw/loss per mille, summing to 1000, from the side to move. */
    val wdl: List<Int>? = null,
    val nodes: Long? = null,
    val nps: Long? = null,
    val timeMs: Long? = null,
    val pv: List<String>,
)

/** `bestmove` is null for `(none)` and `0000` (no legal move). */
data class BestMoveRecord(val bestmove: String?, val ponder: String? = null)

data class IdLine(val field: String, val value: String)

enum class UciState(val wire: String) { STARTING("starting"), IDLE("idle"), SEARCHING("searching"), STOPPING("stopping"), DEAD("dead") }

/** Desktop error codes (`bad_request`, `engine_crashed`, `engine_timeout`, `engine_unavailable`, `aborted`, `internal`). */
fun engineError(code: String, message: String): LunaError = LunaError(code, message)

object UciParser {
    private val UCI_MOVE = Regex("^[a-h][1-8][a-h][1-8][qrbn]?$")
    private val ID_LINE = Regex("^id (name|author) (\\S[^\\r\\n]*)$")
    private val VERSION = Regex("^Stockfish\\s+(\\d+(?:\\.\\d+)*)(?:\\s|$)", RegexOption.IGNORE_CASE)
    private val UNSIGNED = Regex("^\\d+$")
    private val SIGNED = Regex("^-?\\d+$")
    private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
    private val NUMERIC = setOf("depth", "seldepth", "multipv", "nodes", "nps", "time")
    private val TRACKED = NUMERIC + setOf("score", "wdl", "pv", "lowerbound", "upperbound")

    fun isUciMove(value: String): Boolean = UCI_MOVE.matches(value)

    fun parseIdLine(line: String): IdLine? =
        ID_LINE.matchEntire(jsTrim(line))?.let { IdLine(it.groupValues[1], it.groupValues[2]) }

    fun parseBestMoveLine(line: String): BestMoveRecord? {
        val parts = jsSplit(line)
        if (parts[0] != "bestmove" || (parts.size != 2 && parts.size != 4)) return null
        val move = parts[1]
        if (!isUciMove(move) && move != "(none)" && move != "0000") return null
        val best = if (isUciMove(move)) move else null
        if (parts.size == 4) {
            if (parts[2] != "ponder" || !isUciMove(parts[3])) return null
            return BestMoveRecord(best, parts[3])
        }
        return BestMoveRecord(best)
    }

    /** Stockfish may add optional fields: unknown tokens are ignored, every consumed field is validated. */
    fun parseInfoLine(line: String): InfoRecord? {
        val tokens = jsSplit(line)
        if (tokens[0] != "info" || "string" in tokens || "currmove" in tokens) return null
        var depth: Int? = null
        var seldepth: Int? = null
        var multipv = 1
        var score: UciScore? = null
        var bound: String? = null
        var wdl: List<Int>? = null
        var nodes: Long? = null
        var nps: Long? = null
        var time: Long? = null
        var pv: List<String>? = null
        val seen = HashSet<String>()
        var i = 1
        fun integer(signed: Boolean = false): Long? {
            val token = tokens.getOrNull(i++) ?: return null
            if (!(if (signed) SIGNED else UNSIGNED).matches(token)) return null
            val value = token.toLongOrNull() ?: return null
            return if (value in -MAX_SAFE_INTEGER..MAX_SAFE_INTEGER) value else null
        }
        fun Long.toIntOrNull(): Int? = if (this in Int.MIN_VALUE..Int.MAX_VALUE) toInt() else null

        while (i < tokens.size) {
            val token = tokens[i++]
            if (token in TRACKED && !seen.add(token)) return null
            when (token) {
                in NUMERIC -> {
                    val value = integer() ?: return null
                    when (token) {
                        "depth" -> depth = value.toIntOrNull() ?: return null
                        "seldepth" -> seldepth = value.toIntOrNull() ?: return null
                        "multipv" -> multipv = value.toIntOrNull()?.takeIf { it >= 1 } ?: return null
                        "nodes" -> nodes = value
                        "nps" -> nps = value
                        "time" -> time = value
                    }
                }
                "score" -> {
                    val kind = tokens.getOrNull(i++)
                    val value = integer(signed = true)?.toIntOrNull() ?: return null
                    score = when (kind) {
                        "cp" -> UciScore(cp = value)
                        "mate" -> UciScore(mate = value)
                        else -> return null
                    }
                }
                "lowerbound", "upperbound" -> {
                    if (score == null || bound != null) return null
                    bound = token
                }
                "wdl" -> {
                    val w = integer()?.toIntOrNull()
                    val d = integer()?.toIntOrNull()
                    val l = integer()?.toIntOrNull()
                    if (w == null || d == null || l == null || w + d + l != 1000) return null
                    wdl = listOf(w, d, l)
                }
                "pv" -> {
                    val moves = tokens.subList(i, tokens.size).toList()
                    if (moves.isEmpty() || !moves.all(::isUciMove)) return null
                    pv = moves
                    break
                }
            }
        }
        if (depth == null || score == null || pv == null) return null
        return InfoRecord(depth, seldepth, multipv, score, bound, wdl, nodes, nps, time, pv)
    }

    /** `Stockfish 17.1` → `17.1`. Dev builds (`Stockfish dev-…`) have no numeric version. */
    fun stockfishVersion(name: String): String? = VERSION.find(name)?.groupValues?.get(1)

    // JS String.prototype.trim and split(/\s+/) on the trimmed string, which keep "" for an empty line.
    private fun isJsSpace(c: Char): Boolean = c.isWhitespace() || c == '﻿' || c == ' '
    internal fun jsTrim(s: String): String = s.trim(::isJsSpace)
    internal fun jsSplit(line: String): List<String> {
        val t = jsTrim(line)
        if (t.isEmpty()) return listOf("")
        val out = ArrayList<String>()
        var start = -1
        for ((idx, c) in t.withIndex()) {
            if (isJsSpace(c)) {
                if (start >= 0) { out += t.substring(start, idx); start = -1 }
            } else if (start < 0) start = idx
        }
        if (start >= 0) out += t.substring(start)
        return out
    }
}
