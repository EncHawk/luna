package app.luna.chess.coach.chess

import app.luna.chess.coach.Constants
import app.luna.chess.coach.FenError
import app.luna.chess.coach.chess.ChessState.Companion.BISHOP
import app.luna.chess.coach.chess.ChessState.Companion.BLACK
import app.luna.chess.coach.chess.ChessState.Companion.BLACK_COLOR
import app.luna.chess.coach.chess.ChessState.Companion.KING
import app.luna.chess.coach.chess.ChessState.Companion.KNIGHT
import app.luna.chess.coach.chess.ChessState.Companion.PAWN
import app.luna.chess.coach.chess.ChessState.Companion.QUEEN
import app.luna.chess.coach.chess.ChessState.Companion.ROOK
import app.luna.chess.coach.chess.ChessState.Companion.WHITE
import app.luna.chess.coach.chess.ChessState.Companion.colorOf
import app.luna.chess.coach.chess.ChessState.Companion.roleOf

/** Port of server/chess/fen.ts: loose (user input) and strict (engine/UCI) FEN reading, plus serialization. */
internal object Fen {
    class Read(val state: ChessState, val warnings: List<FenWarning>)

    private fun cleanInput(input: String): String {
        var text = JsText.trim(input)
        // Quotes can surround the label, the FEN, or both.
        for (i in 0 until 2) {
            if ((text.startsWith('"') && text.endsWith('"')) || (text.startsWith('\'') && text.endsWith('\''))) {
                // JS slice(1, -1) on a one-character string gives "".
                text = JsText.trim(if (text.length >= 2) text.substring(1, text.length - 1) else "")
            }
            text = JsText.trim(JsText.stripFenLabel(text))
        }
        if (JsText.lower(text) == "startpos") return Constants.START_FEN
        if (text.length >= 7 && (text.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
                text.regionMatches(0, "https://", 0, 8, ignoreCase = true))) {
            text = LichessUrl.fenPath(text)?.replace('_', ' ')
                ?: throw FenError("field_count", "Expected a FEN or Lichess analysis URL")
        }
        return JsText.trim(JsText.collapseSpaces(text))
    }

    private fun isDigits(s: String): Boolean = s.isNotEmpty() && s.all { it in '0'..'9' }

    /** `Number(counter)` for an all-digit string, or null when it is not a safe integer. */
    private fun safeCounter(s: String): Long? {
        val trimmed = s.trimStart('0')
        if (trimmed.isEmpty()) return 0L
        if (trimmed.length > 16) return null
        val value = trimmed.toLong()
        return if (value <= Constants.MAX_SAFE_INTEGER) value else null
    }

    fun read(input: String, loose: Boolean): Read {
        if (!loose && (input.contains('\r') || input.contains('\n') || input.contains('\u0000'))) {
            throw FenError("field_count", "Strict FEN must be one line with six fields")
        }
        val text = if (loose) cleanInput(input) else JsText.trim(input)
        val fields: MutableList<String> = if (text.isNotEmpty()) JsText.splitSpaces(text) else mutableListOf()
        val warnings = mutableListOf<FenWarning>()
        fun warn(code: String, message: String) { warnings.add(FenWarning(code, message)) }
        if (loose) {
            if (fields.size == 1) {
                fields.addAll(listOf("w", "-", "-", "0", "1"))
                warn("assumed_defaults", "Assumed White to move, no castling, no en passant; counters 0 1")
            } else if (fields.size in 2..5) {
                val defaults = listOf("", "w", "-", "-", "0", "1")
                val missing = fields.size
                while (fields.size < 6) fields.add(defaults[fields.size])
                warn("missing_fields", "Filled missing FEN fields from field ${missing + 1} with defaults")
            }
        }
        if (fields.size != 6) throw FenError("field_count", "Expected six FEN fields")
        val (placement, turn, rights, ep) = fields
        val halfmove = fields[4]
        val fullmove = fields[5]
        val ranks = placement.split('/')
        if (ranks.size != 8) throw FenError("rank_count", "Expected exactly eight ranks")
        for ((index, rank) in ranks.withIndex()) {
            if (rank.any { it !in "pnbrqkPNBRQK" && it !in '1'..'8' }) throw FenError("bad_piece", "Unknown piece or digit", mapOf("rank" to 8 - index))
            val width = rank.sumOf { if (it in '1'..'8') it - '0' else 1 }
            if (width != 8) throw FenError("rank_width", "Rank must contain eight squares", mapOf("rank" to 8 - index))
        }
        if (turn != "w" && turn != "b") throw FenError("bad_turn", "Side to move must be w or b")
        for (counter in listOf(halfmove, fullmove)) {
            if (!isDigits(counter) || safeCounter(counter) == null) throw FenError("bad_counter", "Counters must be non-negative safe integers")
        }
        var fullmoves = safeCounter(fullmove)!!
        if (fullmoves == 0L) {
            if (!loose) throw FenError("bad_counter", "Fullmove number must be at least 1")
            fullmoves = 1
            warn("fullmove_zero", "Set fullmove number 0 to 1")
        }
        val board = IntArray(64)
        for ((index, rank) in ranks.withIndex()) {
            var file = 0
            val row = 7 - index
            for (c in rank) {
                if (c in '1'..'8') file += c - '0'
                else {
                    val role = ChessState.roleFromChar(c)
                    board[row * 8 + file] = role or (if (c.isLowerCase()) BLACK else 0)
                    file++
                }
            }
        }
        fun count(color: Int, role: Int): Int = board.count { it != 0 && colorOf(it) == color && roleOf(it) == role }
        for (color in listOf(WHITE, BLACK_COLOR)) {
            if (count(color, KING) != 1) throw FenError("kings", "Expected one king per side")
        }
        if ((ranks[0] + ranks[7]).any { it == 'p' || it == 'P' }) throw FenError("pawns_on_backrank", "Pawns cannot occupy rank 1 or 8")
        for (color in listOf(WHITE, BLACK_COLOR)) {
            val name = if (color == WHITE) "white" else "black"
            val pawns = count(color, PAWN)
            if (pawns > 8) throw FenError("too_many_pawns", "More than eight $name pawns")
            if (board.count { it != 0 && colorOf(it) == color } > 16) throw FenError("too_many_pieces", "More than sixteen $name pieces")
            val promotions = maxOf(0, count(color, QUEEN) - 1) + maxOf(0, count(color, ROOK) - 2) +
                maxOf(0, count(color, BISHOP) - 2) + maxOf(0, count(color, KNIGHT) - 2)
            if (promotions + pawns > 8) throw FenError("impossible_material", "Not enough $name pawns could have promoted")
        }
        if (rights != "-" && (rights.isEmpty() || rights.any { it !in "KQkq" } || rights.toSet().size != rights.length)) {
            throw FenError("bad_castling", "Castling field must contain unique KQkq rights or -")
        }
        var castling = 0L
        for (right in if (rights == "-") "" else rights) {
            val white = right.isUpperCase()
            val bit = if (white) 0 else BLACK
            val backrank = if (white) 0 else 56
            val rookSq = backrank + if (right.lowercaseChar() == 'k') 7 else 0
            if (board[backrank + 4] == (KING or bit) && board[rookSq] == (ROOK or bit)) {
                castling = castling or (1L shl rookSq)
            } else {
                if (!loose) throw FenError("bad_castling", "Castling right $right requires its king and rook on home squares")
                warn("removed_castling", "Removed castling right $right: king or rook is not on its home square")
            }
        }
        var epSquare = -1
        if (ep != "-") {
            val sq = ChessState.parseSquare(ep)
            val forward = if (turn == "w") 8 else -8
            val pawnSq = sq - forward
            val pawn = if (sq >= 0 && pawnSq in 0..63) board[pawnSq] else 0
            val them = if (turn == "w") BLACK_COLOR else WHITE
            val valid = sq >= 0 && ep[1] == (if (turn == "w") '6' else '3') && board[sq] == 0 &&
                board[sq + forward] == 0 && pawn != 0 && roleOf(pawn) == PAWN && colorOf(pawn) == them
            if (valid) epSquare = sq
            else {
                if (!loose) throw FenError("bad_en_passant", "En passant square could not follow a double pawn move")
                warn("removed_en_passant", "Dropped en passant square: no pawn could have just created it")
            }
        }
        val state = ChessState(board, if (turn == "w") WHITE else BLACK_COLOR, castling, epSquare, safeCounter(halfmove)!!, fullmoves)
        // chessops validate(): the side not to move must not be in check.
        val otherKing = state.kingOf(1 - state.turn)
        if (state.attackersTo(otherKing, state.turn, state.occupied()) != 0L) {
            throw FenError("opposite_check", "The side not to move is in check")
        }
        if (state.isImpossibleCheck()) throw FenError("impossible_check", "No legal last move could have caused this check")
        if (state.halfmoves > 100 && loose) warn("fifty_move", "Halfmove clock exceeds 100; the fifty-move rule applies")
        return Read(state, warnings)
    }

    fun serialize(state: ChessState): String {
        val sb = StringBuilder()
        for (row in 7 downTo 0) {
            var empty = 0
            for (file in 0 until 8) {
                val p = state.board[row * 8 + file]
                if (p == 0) { empty++; continue }
                if (empty > 0) { sb.append(empty); empty = 0 }
                val c = ChessState.roleChar(roleOf(p))
                sb.append(if (colorOf(p) == WHITE) c.uppercaseChar() else c)
            }
            if (empty > 0) sb.append(empty)
            if (row > 0) sb.append('/')
        }
        sb.append(if (state.turn == WHITE) " w " else " b ")
        // Rights for White then Black, each in descending square order (h-side first): KQkq.
        val castling = StringBuilder()
        for ((rook, letter) in listOf(7 to 'K', 0 to 'Q', 63 to 'k', 56 to 'q')) {
            if (state.castling and (1L shl rook) != 0L) castling.append(letter)
        }
        sb.append(if (castling.isEmpty()) "-" else castling)
        val ep = state.legalEpSquare()
        sb.append(' ').append(if (ep >= 0) ChessState.squareName(ep) else "-")
        sb.append(' ').append(state.halfmoves).append(' ').append(state.fullmoves)
        return sb.toString()
    }
}

/**
 * The part of the WHATWG URL parser that the desktop relies on: `new URL(text)` for an http(s) Lichess analysis
 * link, then `decodeURIComponent(pathname)` with the `/analysis/` and optional `standard/` prefix removed.
 * Returns null wherever the desktop would throw (wrong host, bad port, not an analysis path, malformed escapes).
 */
internal object LichessUrl {
    fun fenPath(input: String): String? {
        // The URL parser drops leading/trailing C0 controls and spaces, and every ASCII tab or newline.
        val text = input.trim { it <= ' ' }.filter { it != '\t' && it != '\n' && it != '\r' }
        val schemeEnd = text.indexOf(':')
        if (schemeEnd < 0) return null
        val scheme = text.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return null
        var i = schemeEnd + 1
        while (i < text.length && (text[i] == '/' || text[i] == '\\')) i++
        val authorityEnd = text.indexOfAny(charArrayOf('/', '\\', '?', '#'), i).let { if (it < 0) text.length else it }
        val authority = text.substring(i, authorityEnd)
        val hostPort = authority.substring(authority.lastIndexOf('@') + 1)
        val colon = hostPort.lastIndexOf(':')
        val host = (if (colon >= 0) hostPort.substring(0, colon) else hostPort).lowercase()
        if (colon >= 0) {
            val port = hostPort.substring(colon + 1)
            if (!port.all { it in '0'..'9' } || (port.isNotEmpty() && port.trimStart('0').length > 5) ||
                (port.isNotEmpty() && port.toLong() > 65535)) return null
        }
        if (host != "lichess.org" && host != "www.lichess.org") return null
        val pathEnd = text.indexOfAny(charArrayOf('?', '#'), authorityEnd).let { if (it < 0) text.length else it }
        val rawPath = text.substring(authorityEnd, pathEnd).replace('\\', '/')
        val pathname = normalizePath(rawPath)
        if (!pathname.startsWith("/analysis/")) return null
        val decoded = decodeUriComponent(pathname) ?: return null
        return when {
            decoded.startsWith("/analysis/standard/") -> decoded.substring("/analysis/standard/".length)
            decoded.startsWith("/analysis/") -> decoded.substring("/analysis/".length)
            else -> decoded
        }
    }

    private fun isSingleDot(s: String) = s == "." || s.equals("%2e", ignoreCase = true)
    private fun isDoubleDot(s: String) = s == ".." || s.equals(".%2e", ignoreCase = true) ||
        s.equals("%2e.", ignoreCase = true) || s.equals("%2e%2e", ignoreCase = true)

    /** Percent-encodes the path set and resolves dot segments, as the URL parser does for special schemes. */
    private fun normalizePath(raw: String): String {
        val segments = if (raw.isEmpty()) listOf("") else raw.substring(1).split('/')
        val out = ArrayList<String>()
        for ((index, segment) in segments.withIndex()) {
            val last = index == segments.size - 1
            when {
                isDoubleDot(segment) -> { if (out.isNotEmpty()) out.removeAt(out.size - 1); if (last) out.add("") }
                isSingleDot(segment) -> if (last) out.add("")
                else -> out.add(encodePathSegment(segment))
            }
        }
        return "/" + out.joinToString("/")
    }

    private fun encodePathSegment(segment: String): String {
        val sb = StringBuilder()
        for (b in segment.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val encode = c < 0x20 || c == 0x7F || c >= 0x80 || c == ' '.code || c == '"'.code || c == '#'.code ||
                c == '<'.code || c == '>'.code || c == '?'.code || c == '`'.code || c == '{'.code || c == '}'.code
            if (encode) sb.append('%').append("%02X".format(c)) else sb.append(c.toChar())
        }
        return sb.toString()
    }

    /** JS `decodeURIComponent`; null where it throws URIError. */
    private fun decodeUriComponent(s: String): String? {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '%') { out.append(c); i++; continue }
            val bytes = ArrayList<Int>()
            fun hexAt(pos: Int): Int? {
                if (pos + 2 >= s.length || s[pos] != '%') return null
                val hi = Character.digit(s[pos + 1], 16)
                val lo = Character.digit(s[pos + 2], 16)
                if (hi < 0 || lo < 0 || s[pos + 1].code > 0x7F || s[pos + 2].code > 0x7F) return null
                return hi * 16 + lo
            }
            val first = hexAt(i) ?: return null
            i += 3
            if (first < 0x80) { out.append(first.toChar()); continue }
            val extra = when {
                first and 0xE0 == 0xC0 -> 1
                first and 0xF0 == 0xE0 -> 2
                first and 0xF8 == 0xF0 -> 3
                else -> return null
            }
            bytes.add(first)
            repeat(extra) {
                val next = hexAt(i) ?: return null
                if (next and 0xC0 != 0x80) return null
                bytes.add(next)
                i += 3
            }
            var cp = first and (0xFF shr (extra + 2))
            for (k in 1..extra) cp = (cp shl 6) or (bytes[k] and 0x3F)
            val min = intArrayOf(0, 0x80, 0x800, 0x10000)[extra]
            if (cp < min || cp > 0x10FFFF || cp in 0xD800..0xDFFF) return null
            out.appendCodePoint(cp)
        }
        return out.toString()
    }
}
