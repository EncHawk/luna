package app.luna.chess.core.tree

import app.luna.chess.core.ChessGame
import app.luna.chess.core.FenResult
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Squares

/** Result of importing one PGN game into a [MoveTree]. */
sealed interface PgnImport {
    /** [warnings] are learner-readable notes about what the import skipped or trimmed. */
    data class Ok(
        val tree: MoveTree,
        val headers: Map<String, String>,
        val result: String,
        val warnings: List<String> = emptyList(),
    ) : PgnImport
    data class Error(val message: String) : PgnImport
}

/** Parses PGN movetext (with variations, comments and NAGs) using any [ChessGame] for legality. */
object PgnImporter {
    private val headerRegex = Regex("""^\s*\[(\w+)\s+"((?:[^"\\]|\\.)*)"\s*]\s*$""")
    private val results = setOf("1-0", "0-1", "1/2-1/2", "*")

    fun import(pgn: String, game: ChessGame): PgnImport {
        val headers = LinkedHashMap<String, String>()
        val body = StringBuilder()
        for (line in pgn.lines()) {
            val m = headerRegex.matchEntire(line)
            if (m != null) headers[m.groupValues[1]] = m.groupValues[2] else body.append(line).append('\n')
        }
        val startFen = headers["FEN"]?.let {
            when (val r = game.parseFen(it)) {
                is FenResult.Ok -> r.fen
                is FenResult.Error -> return PgnImport.Error("FEN header: ${r.message}")
            }
        } ?: game.startFen
        var tree = MoveTree.start(startFen)
        var cur = MoveTree.ROOT
        val stack = ArrayDeque<Int>()
        var result = headers["Result"] ?: "*"
        val text = body.toString()
        var i = 0
        var moves = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++
                c == '{' -> {
                    val end = text.indexOf('}', i).let { if (it < 0) text.length else it }
                    if (cur != MoveTree.ROOT) tree = tree.withComment(cur, text.substring(i + 1, end).replace(Regex("\\s+"), " "))
                    i = end + 1
                }
                c == ';' -> i = text.indexOf('\n', i).let { if (it < 0) text.length else it }
                c == '(' -> {
                    if (cur == MoveTree.ROOT) return PgnImport.Error("A variation starts before any move")
                    stack.addLast(cur); cur = tree.parentOf(cur)!!; i++
                }
                c == ')' -> {
                    cur = stack.removeLastOrNull() ?: return PgnImport.Error("Unbalanced ')' in movetext"); i++
                }
                else -> {
                    var end = i
                    while (end < text.length && !text[end].isWhitespace() && text[end] !in "{}();") end++
                    val token = text.substring(i, end)
                    i = end
                    when {
                        token in results -> result = token
                        token.startsWith("$") -> token.drop(1).toIntOrNull()?.let { code ->
                            Nag.entries.firstOrNull { it.code == code }?.let { if (cur != MoveTree.ROOT) tree = tree.toggleNag(cur, it) }
                        }
                        token.matches(Regex("""\d+\.*""")) -> Unit
                        else -> {
                            val san = token.replace(Regex("""^\d+\.+"""), "")
                            if (san.isEmpty()) continue
                            val view = game.view(tree.fenAt(cur))
                            val move = matchSan(view, san) ?: return PgnImport.Error("Illegal or ambiguous move “$san” after ${moves / 2 + 1} moves")
                            val after = game.play(view.fen, move.uci) ?: return PgnImport.Error("Could not play $san")
                            val (next, id) = tree.add(cur, move.uci, move.san, after.fen)
                            tree = next; cur = id; moves++
                            // Trailing annotation glyphs written onto the move ("Nf6??").
                            Regex("""[!?]{1,2}$""").find(san)?.value?.let { g -> Nag.entries.firstOrNull { it.glyph == g }?.let { tree = tree.toggleNag(cur, it) } }
                        }
                    }
                }
            }
        }
        if (stack.isNotEmpty()) return PgnImport.Error("Unclosed variation in movetext")
        if (moves == 0 && headers.isEmpty()) return PgnImport.Error("No moves or headers found in the PGN")
        return PgnImport.Ok(tree, headers, result)
    }

    private val sanRegex = Regex("""^([NBRQK])?([a-h])?([1-8])?x?([a-h][1-8])(?:=?([NBRQ]))?$""")

    /** Lenient SAN matcher: tolerates check marks, annotations, "0-0" and missing or extra disambiguation. */
    fun matchSan(view: PositionView, raw: String): Move? {
        val token = raw.replace(Regex("""[+#!?]+$"""), "").replace("e.p.", "").replace('0', 'O').trim()
        view.legalMoves.firstOrNull { it.uci == raw.lowercase() }?.let { return it }
        if (token == "O-O" || token == "O-O-O") {
            return view.legalMoves.firstOrNull { it.castle && it.san.trimEnd('+', '#') == token }
        }
        val m = sanRegex.matchEntire(token) ?: return null
        val (pieceLetter, fromFile, fromRank, dest, promo) = m.destructured
        val type = if (pieceLetter.isEmpty()) PieceType.PAWN else PieceType.fromLetter(pieceLetter[0])!!
        val to = Squares.parse(dest) ?: return null
        val promotion = promo.takeIf { it.isNotEmpty() }?.let { PieceType.fromLetter(it[0]) }
        val candidates = view.legalMoves.filter { mv ->
            mv.to == to && view.board[mv.from]?.type == type &&
                (fromFile.isEmpty() || Squares.file(mv.from) == fromFile[0] - 'a') &&
                (fromRank.isEmpty() || Squares.rank(mv.from) == fromRank[0] - '1') &&
                (mv.promotion == promotion || (promotion == null && mv.promotion == PieceType.QUEEN))
        }
        return candidates.singleOrNull()
    }
}
