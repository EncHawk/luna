package app.luna.chess.coach.pgn

import app.luna.chess.coach.Constants
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.JsText
import app.luna.chess.coach.chess.Position
import java.security.MessageDigest
import java.util.regex.Pattern

data class GamePly(val ply: Int, val uci: String, val san: String, val fenBefore: String, val fenAfter: String)

/** One imported game (desktop `ParsedGame`). [headers] keeps the PGN order, seven-tag roster first. */
data class ParsedGame(
    val initialFen: String,
    val plies: List<GamePly>,
    val headers: Map<String, String>,
    val white: String,
    val black: String,
    val result: String,
    val warnings: List<String>,
    val pgn: String,
)

/**
 * Thrown where the desktop surfaces a plain `Error` from chessops instead of an AppError (a `[FEN]` header that the
 * strict reader accepts but chessops cannot set up, for example a counter longer than four digits).
 */
class PgnSetupException(message: String) : RuntimeException(message)

/** Port of server/chess/pgn.ts. */
object Pgn {
    const val MAX_BYTES = 1024 * 1024
    const val MAX_GAMES = 50

    private fun invalid(game: Int, ply: Int, token: String, reason: String? = null): Nothing {
        val details = linkedMapOf<String, Any?>("game" to game, "ply" to ply, "token" to token)
        if (reason != null) details["reason"] = reason
        throw LunaError("invalid_pgn", "Game $game, ply $ply: $token", details)
    }

    /** `new TextEncoder().encode(text).length`: lone surrogates count as U+FFFD (3 bytes). */
    internal fun utf8Length(text: String): Int {
        var n = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.code < 0x80 -> n += 1
                c.code < 0x800 -> n += 2
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> { n += 4; i++ }
                else -> n += 3
            }
            i++
        }
        return n
    }

    /**
     * Why chessops `startingPosition` would reject these headers after the strict reader accepted the FEN, or null.
     * Only standard chess reaches this point, so the differences are chessops' field split and its 4-digit clocks.
     */
    internal fun nativeStartError(headers: Map<String, String>): String? {
        val fen = headers["FEN"]
        if (fen.isNullOrEmpty()) return null
        val parts = fen.split(SPLIT_FIELDS)
        // The strict reader trimmed the FEN; chessops does not, so outer whitespace shifts or adds fields.
        if (parts.size > 1 && parts[0].isEmpty()) return "ERR_TURN"
        if (parts.size >= 5 && !SMALL_UINT.matcher(parts[4]).matches()) return "ERR_HALFMOVES"
        if (parts.size >= 6 && !SMALL_UINT.matcher(parts[5]).matches()) return "ERR_FULLMOVES"
        if (parts.size > 6) return "ERR_REMAINING_CHECKS"
        return null
    }

    private val SPLIT_FIELDS = Regex("[${JsRe.WS}_]+")
    private val SMALL_UINT: Pattern = Pattern.compile("\\d{1,4}")

    internal class Replay(val initialFen: String, val plies: List<GamePly>)

    internal fun replayGame(game: PgnGame, index: Int = 1): Replay {
        val variant = game.headers["Variant"]
        if (variant != null && variant.lowercase() != "standard") invalid(index, 0, variant, "unsupported_variant")
        if (game.headers.containsKey("FEN") && game.headers["SetUp"] != "1") invalid(index, 0, "FEN requires SetUp 1")
        val fen = game.headers["FEN"]
        var position = try {
            Position.fromStrictFen(fen ?: Constants.START_FEN)
        } catch (e: LunaError) {
            invalid(index, 0, fen ?: "start", "invalid_start")
        }
        nativeStartError(game.headers)?.let { throw PgnSetupException(it) }
        val initialFen = position.fen()
        val plies = ArrayList<GamePly>()
        for (node in game.mainline()) {
            val uci = position.parseSan(node.san) ?: invalid(index, plies.size + 1, node.san)
            val move = position.legalMoves().first { it.uci == uci }
            val after = position.play(uci)
            plies.add(GamePly(plies.size + 1, uci, move.san, position.fen(), after.fen()))
            position = after
        }
        return Replay(initialFen, plies)
    }

    private val RESULTS = setOf("1-0", "0-1", "1/2-1/2", "*")
    private const val NOT_WS = "[^${JsRe.WS}(){};]+"
    private val LEXER: Pattern = Pattern.compile(
        "[${JsRe.WS}]+|%[^\\n]*|;[^\\n]*|\\{[^}]*\\}?" +
            "|\\[[A-Za-z0-9_+#=:-]+[${JsRe.WS}]+\"(?:[^\"\\\\]|\\\\${JsRe.DOT})*\"\\]" +
            "|\\(|\\)|\\$\\d+|\\d+\\.(?:\\.\\.)?|$NOT_WS",
    )
    private val SKIPPED = Pattern.compile("\\$.*|\\d+\\..*|[!?]+", Pattern.DOTALL)
    private val TRAILING_NAGS = Regex("(?:\\$\\d+)+\\z")
    private val TRAILING_MARKS = Regex("[!?]+\\z")

    /**
     * Parses every game of a PGN (up to 50, at most 1 MB). Side lines are skipped with a warning; a game without a
     * result is kept with a "stopped at ply N" warning. A lexical guard rejects any token that is not a complete SAN
     * move, so malformed moves cannot silently disappear.
     */
    fun parsePgnText(text: String): List<ParsedGame> {
        if (utf8Length(text) > MAX_BYTES) throw LunaError("payload_too_large", "PGN exceeds 1 MB")
        val games = ArrayList<ParsedGame>()
        var headers = ArrayList<String>()
        var tokens = ArrayList<String>()
        var variations = 0
        var nesting = 0
        var ended = false

        fun finish() {
            if (headers.isEmpty() && tokens.isEmpty()) return
            if (games.size >= MAX_GAMES) invalid(MAX_GAMES + 1, 0, "More than 50 games")
            val pgn = headers.joinToString("\n") + "\n\n" + tokens.joinToString(" ")
            val game = PgnParser.parse(pgn).firstOrNull() ?: invalid(games.size + 1, 0, "Empty game")
            val warnings = ArrayList<String>()
            // Verify the parser consumed each complete SAN token rather than a substring of it.
            val moves = tokens.filter { it !in RESULTS }
            for ((i, token) in moves.withIndex()) {
                val line = PgnParser.parse(token).firstOrNull()?.mainline()
                if (line == null || line.size != 1 || line[0].san != token.replace('0', 'O').replace('o', 'O')) {
                    invalid(games.size + 1, i + 1, token)
                }
            }
            val replay = replayGame(game, games.size + 1)
            if (variations != 0) warnings.add("Skipped $variations variation(s)")
            if (!ended || nesting != 0) warnings.add("stopped at ply ${replay.plies.size}")
            games.add(ParsedGame(
                initialFen = replay.initialFen,
                plies = replay.plies,
                headers = LinkedHashMap(game.headers),
                white = game.headers["White"] ?: "?",
                black = game.headers["Black"] ?: "?",
                result = game.headers["Result"] ?: "*",
                warnings = warnings,
                pgn = pgn,
            ))
            headers = ArrayList(); tokens = ArrayList(); variations = 0; nesting = 0; ended = false
        }

        val matcher = LEXER.matcher(text)
        var offset = 0
        while (offset < text.length) {
            matcher.region(offset, text.length)
            if (!matcher.lookingAt()) invalid(games.size + 1, tokens.size + 1, text.substring(offset, minOf(text.length, offset + 30)))
            offset = matcher.end()
            var token = matcher.group()
            val first = token[0]
            if (JsText.isSpace(first) || first == '%' || first == ';' || first == '{') continue
            if (first == '[') {
                if (tokens.isNotEmpty()) finish()
                headers.add(token)
                continue
            }
            if (token == "(") { nesting++; variations++; continue }
            if (token == ")") {
                if (nesting == 0) invalid(games.size + 1, tokens.size + 1, token)
                nesting--
                continue
            }
            if (nesting != 0 || SKIPPED.matcher(token).matches()) continue
            if (ended) finish()
            token = token.replace(TRAILING_NAGS, "").replace(TRAILING_MARKS, "")
            tokens.add(token)
            if (token in RESULTS) ended = true
        }
        finish()
        if (games.isEmpty()) invalid(1, 0, "No games found")
        return games
    }

    /** SHA-1 over `JSON.stringify([initialFen, ucis, white, black, Date ?? ""])`, as the desktop computes it. */
    fun dedupeKey(game: ParsedGame): String {
        val json = StringBuilder("[")
        json.append(jsonString(game.initialFen)).append(",[")
        game.plies.forEachIndexed { i, ply -> if (i > 0) json.append(','); json.append(jsonString(ply.uci)) }
        json.append("],").append(jsonString(game.white)).append(',').append(jsonString(game.black)).append(',')
            .append(jsonString(game.headers["Date"] ?: "")).append(']')
        val digest = MessageDigest.getInstance("SHA-1").digest(json.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** `JSON.stringify` for a string (well-formed: lone surrogates are escaped). */
    internal fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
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
                c.code < 0x20 -> sb.append("\\u%04x".format(c.code))
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(c).append(s[i + 1]); i++ }
                Character.isSurrogate(c) -> sb.append("\\u%04x".format(c.code))
                else -> sb.append(c)
            }
            i++
        }
        return sb.append('"').toString()
    }
}
