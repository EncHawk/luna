package app.luna.chess.data.store

import app.luna.chess.core.GameSource
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Phase
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.ThemeTag

/** The strings the desktop writes in its columns and JSON (shared/schemas.ts), mapped to the `:core` enums. */
object Codes {
    fun side(side: Side): String = if (side == Side.WHITE) "w" else "b"
    fun side(code: String?): Side? = when (code) { "w" -> Side.WHITE; "b" -> Side.BLACK; else -> null }

    /** `pgn`, `lichess`, `chesscom`; `sample` is phone-only (bundled sample games). */
    fun source(source: GameSource): String = source.name.lowercase()
    fun source(code: String): GameSource = GameSource.entries.firstOrNull { it.name.lowercase() == code } ?: GameSource.PGN

    fun status(status: ReviewStatus): String = status.name.lowercase()
    fun status(code: String): ReviewStatus = ReviewStatus.entries.firstOrNull { it.name.lowercase() == code } ?: ReviewStatus.FAILED

    /** `best`, `good`, `inaccuracy`, `mistake`, `blunder`, `only_move`. */
    fun classification(c: Classification): String = c.name.lowercase()
    fun classification(code: String): Classification? = Classification.entries.firstOrNull { it.name.lowercase() == code }

    fun phase(p: Phase): String = p.name.lowercase()
    fun phase(code: String): Phase? = Phase.entries.firstOrNull { it.name.lowercase() == code }

    /** themeTagSchema order, which the deck statistics follow. */
    val THEME_TAGS: List<String> = ThemeTag.entries.map { it.name.lowercase() }
    fun tag(code: String): ThemeTag? = ThemeTag.entries.firstOrNull { it.name.lowercase() == code }

    val CLASSIFICATIONS: List<String> = Classification.entries.map { it.name.lowercase() }
    val PHASES: List<String> = Phase.entries.map { it.name.lowercase() }
}

/** Desktop AppError codes the repositories raise (`not_found`, `bad_request`). */
class DataException(val code: String, message: String) : RuntimeException(message)
