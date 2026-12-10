package app.luna.chess.core.fake

import app.luna.chess.core.ChessGame
import app.luna.chess.core.FenResult
import app.luna.chess.core.PgnMove
import app.luna.chess.core.PgnResult
import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.core.tree.PgnImporter

class FakeChessGame : ChessGame {
    override val startFen: String = Rules.START_FEN

    private val cache = object : LinkedHashMap<String, PositionView>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PositionView>?) = size > 512
    }

    override fun view(fen: String): PositionView {
        synchronized(cache) { cache[fen]?.let { return it } }
        val p = Rules.parse(fen)
        val legal = Rules.legalMoves(p)
        val view = PositionView(
            fen = p.toFen(),
            board = p.board.toList(),
            turn = p.turn,
            legalMoves = legal,
            inCheck = Rules.inCheck(p, p.turn),
            status = Rules.status(p, legal),
            material = Rules.material(p),
        )
        synchronized(cache) { cache[fen] = view }
        return view
    }

    override fun play(fen: String, uci: String): PositionView? {
        val before = view(fen)
        val move = before.legalMoves.firstOrNull { it.uci == uci }
            ?: before.legalMoves.firstOrNull { uci.length == 4 && it.uci == uci + "q" }
            ?: return null
        val after = Rules.apply(Rules.parse(before.fen), move)
        return view(after.toFen()).copy(lastMove = move)
    }

    override fun parseFen(input: String): FenResult {
        var text = input.trim()
        if (text.isEmpty() || text.equals("startpos", ignoreCase = true)) return FenResult.Ok(startFen)
        // Lichess analysis links carry the FEN in the path with underscores for spaces.
        Regex("""lichess\.org/analysis/(?:standard/)?([^?#]+)""").find(text)?.let { text = it.groupValues[1].replace('_', ' ') }
        val parts = text.split(Regex("\\s+"))
        val warnings = ArrayList<String>()
        if (parts.size < 2) warnings += "Assumed White to move"
        if (parts.size < 3) warnings += "Assumed no castling rights"
        val padded = (parts + listOf("w", "-", "-", "0", "1").drop(parts.size - 1)).take(6).joinToString(" ")
        return try {
            val p = Rules.parse(padded)
            val requested = parts.getOrNull(2) ?: "-"
            if (requested != "-" && p.castling != requested) warnings += "Removed castling rights that the king and rooks no longer have"
            FenResult.Ok(p.toFen(), warnings)
        } catch (e: IllegalArgumentException) {
            FenResult.Error(e.message ?: "Invalid FEN")
        }
    }

    override fun parsePgn(pgn: String): PgnResult = when (val r = PgnImporter.import(pgn, this)) {
        is PgnImport.Error -> PgnResult.Error(r.message)
        is PgnImport.Ok -> PgnResult.Ok(
            r.headers, r.tree.rootFen,
            r.tree.mainline.map { r.tree.node(it) }.map { PgnMove(it.uci, it.san, it.fen) },
        )
    }

    override fun opening(sanLine: List<String>): Opening? {
        val clean = sanLine.map { it.trimEnd('+', '#') }
        return OPENINGS.filter { (moves, _) -> moves.size <= clean.size && clean.subList(0, moves.size) == moves }
            .maxByOrNull { it.first.size }?.second
    }

    companion object {
        /** A tiny ECO table (public facts) so the opening strip has something to show offline. */
        private val OPENINGS: List<Pair<List<String>, Opening>> = listOf(
            "e4" to Opening("B00", "King's Pawn Game"),
            "e4 e5" to Opening("C20", "King's Pawn Game: Open Game"),
            "e4 e5 Nf3" to Opening("C40", "King's Knight Opening"),
            "e4 e5 Nf3 d6" to Opening("C41", "Philidor Defence"),
            "e4 e5 Nf3 Nc6 Bc4" to Opening("C50", "Italian Game"),
            "e4 e5 Nf3 Nc6 Bb5" to Opening("C60", "Ruy Lopez"),
            "e4 e5 f4" to Opening("C30", "King's Gambit"),
            "e4 e5 f4 exf4" to Opening("C33", "King's Gambit Accepted"),
            "e4 e5 f4 exf4 Bc4" to Opening("C33", "King's Gambit Accepted: Bishop's Gambit"),
            "e4 e5 Bc4" to Opening("C23", "Bishop's Opening"),
            "e4 e5 Qh5" to Opening("C20", "Wayward Queen Attack"),
            "e4 c5" to Opening("B20", "Sicilian Defence"),
            "e4 e6" to Opening("C00", "French Defence"),
            "e4 c6" to Opening("B10", "Caro-Kann Defence"),
            "d4" to Opening("A40", "Queen's Pawn Game"),
            "d4 d5 c4" to Opening("D06", "Queen's Gambit"),
            "d4 Nf6 c4 g6" to Opening("E60", "King's Indian Defence"),
            "c4" to Opening("A10", "English Opening"),
            "Nf3" to Opening("A04", "Zukertort Opening"),
        ).map { (line, opening) -> line.split(' ') to opening }
    }
}
