package app.luna.chess.core

import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.core.tree.PgnImporter

/**
 * Chess rules provider. Screens never compute legality themselves: every legal move, SAN, status and
 * material count comes from here (the web app gets the same facts from PositionView over HTTP).
 * A later worker may back this with the native Stockfish core; the fake is a small pure-Kotlin generator.
 */
interface ChessGame {
    val startFen: String

    /** Full view of a FEN. Throws [IllegalArgumentException] for a FEN that [parseFen] would reject. */
    fun view(fen: String): PositionView

    /** Plays a UCI move. Returns null when the move is illegal. The result has [PositionView.lastMove] set. */
    fun play(fen: String, uci: String): PositionView?

    /**
     * Validates user input ("startpos", a FEN, a bare piece placement or a Lichess analysis link).
     * Tolerant mode (the default, for pasted text) repairs what it safely can and reports each repair as a
     * warning. Strict mode (`strict = true`, for stored or engine-bound FENs) rejects anything that needs
     * a repair. Codes match the desktop `FenError`/`FenWarning` codes (see [FenCodes]).
     */
    fun parseFen(input: String, strict: Boolean = false): FenResult

    /**
     * Parses the first PGN game's headers and mainline (the desktop game import: side lines are skipped).
     * Use [importPgnTree] to keep side lines, comments and NAGs.
     */
    fun parsePgn(pgn: String): PgnResult

    /**
     * The first PGN game as an analysis tree with side lines, comments and NAGs (desktop `parsePgnTree`).
     * The default replays the movetext through this interface with [PgnImporter]; a rules core with its
     * own PGN reader overrides it.
     */
    fun importPgnTree(pgn: String): PgnImport = PgnImporter.import(pgn, this)

    /** Opening name for a mainline of SAN moves from the start position, or null when unknown. */
    fun opening(sanLine: List<String>): Opening?
}

sealed interface FenResult {
    /** [warnings] are learner-readable; [warningCodes] are the matching desktop codes, in the same order. */
    data class Ok(val fen: String, val warnings: List<String> = emptyList(), val warningCodes: List<String> = emptyList()) : FenResult
    data class Error(val message: String, val code: String = FenCodes.INVALID) : FenResult
}

/** Desktop FEN error and warning codes (server/chess/fen.ts), kept as strings for 1:1 parity. */
object FenCodes {
    const val INVALID = "invalid"
    const val FIELD_COUNT = "field_count"
    const val RANK_COUNT = "rank_count"
    const val RANK_WIDTH = "rank_width"
    const val BAD_PIECE = "bad_piece"
    const val BAD_TURN = "bad_turn"
    const val BAD_COUNTER = "bad_counter"
    const val KINGS = "kings"
    const val PAWNS_ON_BACKRANK = "pawns_on_backrank"
    const val TOO_MANY_PAWNS = "too_many_pawns"
    const val TOO_MANY_PIECES = "too_many_pieces"
    const val IMPOSSIBLE_MATERIAL = "impossible_material"
    const val BAD_CASTLING = "bad_castling"
    const val BAD_EN_PASSANT = "bad_en_passant"
    const val OPPOSITE_CHECK = "opposite_check"
    const val IMPOSSIBLE_CHECK = "impossible_check"

    // Warnings (tolerant mode only).
    const val ASSUMED_DEFAULTS = "assumed_defaults"
    const val MISSING_FIELDS = "missing_fields"
    const val FULLMOVE_ZERO = "fullmove_zero"
    const val REMOVED_CASTLING = "removed_castling"
    const val REMOVED_EN_PASSANT = "removed_en_passant"
    const val FIFTY_MOVE = "fifty_move"
}

data class PgnMove(val uci: String, val san: String, val fenAfter: String)

sealed interface PgnResult {
    data class Ok(val headers: Map<String, String>, val initialFen: String, val moves: List<PgnMove>) : PgnResult
    data class Error(val message: String) : PgnResult
}
