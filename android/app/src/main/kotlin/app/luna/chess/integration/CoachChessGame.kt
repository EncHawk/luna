package app.luna.chess.integration

import app.luna.chess.coach.FenError
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.MoveFlag
import app.luna.chess.coach.chess.Position
import app.luna.chess.core.ChessGame
import app.luna.chess.core.FenCodes
import app.luna.chess.core.FenResult
import app.luna.chess.core.PgnMove
import app.luna.chess.core.PgnResult
import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Material
import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.core.tree.PgnImporter
import app.luna.chess.coach.chess.Move as CoachMove
import app.luna.chess.core.model.Move as CoreMove

/**
 * I1: [ChessGame] backed by the `:coach` rules core (the port of the desktop `server/chess`), mapped onto
 * the `:core` types the screens use. Mapping agreed with luna-15:
 *
 * - `parseFen` → `Position.importFen` (tolerant, desktop warnings) or `Position.fromStrictFen` (strict).
 *   `FenError.reason` becomes [FenResult.Error.code]; warning codes pass through unchanged.
 * - `play` → `Position.fromStrictFen(fen).play(uci)`; `illegal_move` becomes `null`.
 * - `view` → `Position.fromFen` (FENs from the app are canonical; loose reading only repairs old data).
 * - PGN goes through [PgnImporter], which needs only this interface, until `:coach` ports `pgn-tree.ts`.
 * - Opening names come from [openings] until `:coach` ports the CC0 openings table (SPEC-ANDROID 3.2).
 */
class CoachChessGame(
    private val openings: ChessGame = FakeChessGame(),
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

    override fun parsePgn(pgn: String): PgnResult = when (val r = PgnImporter.import(pgn, this)) {
        is PgnImport.Error -> PgnResult.Error(r.message)
        is PgnImport.Ok -> PgnResult.Ok(
            r.headers, r.tree.rootFen,
            r.tree.mainline.map { r.tree.node(it) }.map { PgnMove(it.uci, it.san, it.fen) },
        )
    }

    override fun opening(sanLine: List<String>): Opening? = openings.opening(sanLine)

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
