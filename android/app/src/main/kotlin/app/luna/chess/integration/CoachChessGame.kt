package app.luna.chess.integration

import app.luna.chess.coach.FenError
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.openings.Openings
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.coach.pgn.PgnSetupException
import app.luna.chess.coach.pgn.PgnTrees
import app.luna.chess.core.ChessGame
import app.luna.chess.core.FenCodes
import app.luna.chess.core.FenResult
import app.luna.chess.core.PgnMove
import app.luna.chess.core.PgnResult
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Material
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.coach.chess.Move as CoachMove
import app.luna.chess.coach.openings.Opening as CoachOpening
import app.luna.chess.coach.tree.MoveNode as CoachNode
import app.luna.chess.core.model.Move as CoreMove

/**
 * I1: [ChessGame] backed by the `:coach` rules core (the port of the desktop `server/chess`), mapped onto
 * the `:core` types the screens use. Mapping agreed with luna-15:
 *
 * - `parseFen` → `Position.importFen` (tolerant, desktop warnings) or `Position.fromStrictFen` (strict).
 *   `FenError.reason` becomes [FenResult.Error.code]; warning codes pass through unchanged.
 * - `play` → `Position.fromStrictFen(fen).play(uci)`; `illegal_move` becomes `null`.
 * - `view` → `Position.fromFen` (FENs from the app are canonical; loose reading only repairs old data).
 * - `parsePgn` → `Pgn.parsePgnText` (desktop game import: first game, side lines skipped);
 *   `importPgnTree` → `PgnTrees.parsePgnTree` (side lines, comments, NAGs, desktop size limits).
 *   `LunaError` messages become [PgnResult.Error] / [PgnImport.Error] messages.
 * - `opening` replays the SAN line and asks `Openings.deepestOpening` over the bundled CC0 table
 *   (SPEC-ANDROID 3.2), like the desktop `/api/opening` over the line's FENs. A missing table → null.
 */
class CoachChessGame(
    private val openingTable: () -> Map<String, CoachOpening>? = Openings::bundledTable,
    private val cacheSize: Int = 512,
) : ChessGame {
    override val startFen: String = Position.start().fen()

    /** Views are pure functions of the FEN; an access-ordered LRU keeps scrubbing a game cheap. */
    private val cache = object : LinkedHashMap<String, PositionView>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PositionView>?) = size > cacheSize
    }

    override fun view(fen: String): PositionView {
        synchronized(cache) { cache[fen]?.let { return it } }
        val position = try {
            Position.fromFen(fen)
        } catch (e: LunaError) {
            throw IllegalArgumentException(e.message ?: "Invalid FEN", e)
        }
        val view = toView(position)
        synchronized(cache) { cache[fen] = view; cache[view.fen] = view }
        return view
    }

    override fun play(fen: String, uci: String): PositionView? {
        val before = strictOrLoose(fen)
        val move = before.legalMoves().firstOrNull { it.uci == uci } ?: return null
        val after = try {
            before.play(uci)
        } catch (e: LunaError) {
            if (e.code == ILLEGAL_MOVE) return null
            throw IllegalArgumentException(e.message ?: "Move failed", e)
        }
        return view(after.fen()).copy(lastMove = toMove(move))
    }

    override fun parseFen(input: String, strict: Boolean): FenResult = try {
        if (strict) {
            FenResult.Ok(Position.fromStrictFen(input).fen())
        } else {
            val imported = Position.importFen(input)
            FenResult.Ok(imported.position.fen(), imported.warnings.map { it.message }, imported.warnings.map { it.code })
        }
    } catch (e: FenError) {
        FenResult.Error(e.message ?: "Invalid FEN", e.reason)
    } catch (e: LunaError) {
        FenResult.Error(e.message ?: "Invalid FEN", e.code.ifBlank { FenCodes.INVALID })
    }

    override fun parsePgn(pgn: String): PgnResult = try {
        val game = Pgn.parsePgnText(pgn).firstOrNull()
        if (game == null) PgnResult.Error("No moves found")
        else PgnResult.Ok(game.headers, game.initialFen, game.plies.map { PgnMove(it.uci, it.san, it.fenAfter) })
    } catch (e: LunaError) {
        PgnResult.Error(e.message ?: "Invalid PGN")
    } catch (e: PgnSetupException) {
        PgnResult.Error("FEN header: ${e.message}")
    }

    override fun importPgnTree(pgn: String): PgnImport = try {
        val parsed = PgnTrees.parsePgnTree(pgn)
        var tree = MoveTree.start(parsed.initialFen)
        fun graft(parent: Int, children: List<CoachNode>) {
            for (child in children) {
                val (next, id) = tree.add(parent, child.uci, child.san, child.fen)
                tree = next
                child.comment?.takeIf { it.isNotBlank() }?.let { tree = tree.withComment(id, it) }
                // :core keeps one move-quality glyph per move (as the web editor does); other NAG codes have no UI.
                child.nags.orEmpty().firstNotNullOfOrNull { code -> Nag.entries.firstOrNull { it.code == code } }
                    ?.let { tree = tree.toggleNag(id, it) }
                graft(id, child.children)
            }
        }
        graft(MoveTree.ROOT, parsed.children)
        PgnImport.Ok(tree, parsed.headers, parsed.headers["Result"] ?: "*", parsed.warnings)
    } catch (e: LunaError) {
        PgnImport.Error(e.message ?: "Invalid PGN")
    }

    /** The previous call's line and FENs, so scrubbing a game replays only the changed tail. */
    private var lastLine: List<String> = emptyList()
    private var lastFens: List<String> = emptyList()

    override fun opening(sanLine: List<String>): Opening? {
        val table = openingTable() ?: return null
        val fens = synchronized(this) {
            var common = 0
            while (common < sanLine.size && common < lastLine.size && common + 1 < lastFens.size && sanLine[common] == lastLine[common]) common++
            val out = ArrayList<String>(sanLine.size + 1)
            if (common > 0) out.addAll(lastFens.subList(0, common + 1)) else out.add(startFen)
            var position = Position.fromStrictFen(out.last())
            for (san in sanLine.subList(common, sanLine.size)) {
                val uci = position.parseSan(san) ?: break
                position = position.play(uci)
                out.add(position.fen())
            }
            lastLine = sanLine.subList(0, out.size - 1).toList(); lastFens = out
            out
        }
        return Openings.deepestOpening(table, fens)?.let { Opening(it.eco, it.name) }
    }

    /** Stored and engine FENs are strict; anything else (old data, hand edits) is read tolerantly. */
    private fun strictOrLoose(fen: String): Position = try {
        Position.fromStrictFen(fen)
    } catch (_: FenError) {
        try {
            Position.fromFen(fen)
        } catch (e: LunaError) {
            throw IllegalArgumentException(e.message ?: "Invalid FEN", e)
        }
    }

    private fun toView(p: Position): PositionView {
        val board = arrayOfNulls<Piece>(64)
        for (lp in p.pieces()) board[square(lp.square)] = Piece(side(lp.color), pieceType(lp.type))
        val st = p.status()
        val status = when {
            st.checkmate -> GameStatus.CHECKMATE
            st.stalemate -> GameStatus.STALEMATE
            st.insufficientMaterial -> GameStatus.INSUFFICIENT_MATERIAL
            st.fiftyMoveRule -> GameStatus.FIFTY_MOVE
            else -> GameStatus.ONGOING
        }
        val material = p.material()
        return PositionView(
            fen = p.fen(),
            board = board.toList(),
            turn = side(p.turn),
            legalMoves = p.legalMoves().map(::toMove),
            inCheck = st.check,
            status = status,
            material = Material(material.white, material.black),
        )
    }

    companion object {
        const val ILLEGAL_MOVE = "illegal_move"

        internal fun toMove(m: CoachMove): CoreMove = CoreMove(
            uci = m.uci,
            san = m.san,
            from = square(m.from),
            to = square(m.to),
            promotion = m.promotion?.let(::pieceType),
            capture = MoveFlag.CAPTURE in m.flags,
            check = MoveFlag.CHECK in m.flags,
            mate = MoveFlag.MATE in m.flags,
            castle = MoveFlag.CASTLE in m.flags,
            captured = m.captured?.let(::pieceType),
        )

        private fun square(name: String): Int = Squares.parse(name) ?: error("Bad square from :coach: $name")
        private fun side(c: Color): Side = if (c == Color.WHITE) Side.WHITE else Side.BLACK
        private fun pieceType(letter: String): PieceType =
            PieceType.fromLetter(letter.single()) ?: error("Bad piece type from :coach: $letter")
    }
}
