package app.luna.chess.core.fake

import app.luna.chess.core.GuessResult
import app.luna.chess.core.Hint
import app.luna.chess.core.SocraticCoach
import app.luna.chess.core.SocraticRound
import app.luna.chess.core.SocraticSource
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Squares
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Guess-the-move rounds over [FakeBrain]; the answer never leaves this class before [guess]. */
class FakeSocraticCoach internal constructor(
    private val chess: FakeChessGame,
    private val brain: FakeBrain,
    private val reviews: FakeReviewRepository,
    private val deck: FakeDeckRepository,
    private val stepMillis: Long,
) : SocraticCoach {
    private data class Round(val fen: String, var hints: Int = 0)
    private val rounds = HashMap<String, Round>()
    private var counter = 0

    override suspend fun start(source: SocraticSource): SocraticRound {
        delay(stepMillis * 2)
        val (fen, label) = when (source) {
            is SocraticSource.FromFen -> chess.view(source.fen).fen to "Current board"
            is SocraticSource.FromReview -> {
                val review = reviews.reviewNow(source.reviewId) ?: throw IllegalArgumentException("Review ${source.reviewId} not found or not finished")
                val game = reviews.gameNow(review.gameId)!!
                val ply = source.ply ?: review.plies.filter { it.classification.isError }.maxByOrNull { it.loss }?.ply
                    ?: throw IllegalArgumentException("This review has no mistakes to practise")
                game.plies[ply - 1].fenBefore to "Review mistake · ply $ply"
            }
            is SocraticSource.FromCard -> {
                val card = source.cardId?.let { deck.card(it) } ?: deck.dueCards().firstOrNull()
                    ?: throw IllegalArgumentException("No due card to practise")
                card.fen to "Deck card · ${card.source}"
            }
        }
        require(chess.view(fen).legalMoves.isNotEmpty()) { "The game is over in this position" }
        val handle = "h${++counter}"
        rounds[handle] = Round(fen)
        return SocraticRound(handle, fen, label)
    }

    override suspend fun hint(handleId: String): Hint {
        delay(stepMillis)
        val round = rounds[handleId] ?: throw IllegalArgumentException("Round expired")
        require(round.hints < 3) { "No hints left" }
        val best = brain.rank(round.fen).first().move
        round.hints++
        val cap = SocraticCoach.SCORE_CAPS[round.hints]
        val piece = chess.view(round.fen).board[best.from]?.type?.name?.lowercase() ?: "piece"
        return when (round.hints) {
            1 -> Hint(1, "Theme", if (best.capture || best.check) "Look for a forcing move: a check or a capture." else "No forcing move is needed: improve your least active piece.", emptyList(), cap)
            2 -> Hint(2, "Piece", "The key move is made by your $piece on ${Squares.name(best.from)}.", listOf(best.from), cap)
            else -> Hint(3, "Destination file", "It lands on the ${'a' + Squares.file(best.to)}-file.", (0..7).map { Squares.of(Squares.file(best.to), it) }, cap)
        }
    }

    override suspend fun guess(handleId: String, uci: String): GuessResult {
        delay(stepMillis * 3)
        val round = rounds[handleId] ?: throw IllegalArgumentException("Round expired")
        val view = chess.view(round.fen)
        val move = view.legalMoves.firstOrNull { it.uci == uci } ?: throw IllegalArgumentException("Choose a legal move")
        val ranked = brain.rank(view.fen)
        val best = ranked.first()
        val mine = ranked.first { it.move.uci == uci }
        val index = ranked.indexOf(mine)
        val loss = (brain.winFor(best.score, view.turn) - brain.winFor(mine.score, view.turn)).coerceAtLeast(0.0)
        val cap = SocraticCoach.SCORE_CAPS[round.hints]
        val classification = when {
            index == 0 -> Classification.BEST
            loss < 8 -> Classification.GOOD
            loss < 14 -> Classification.INACCURACY
            loss < 25 -> Classification.MISTAKE
            else -> Classification.BLUNDER
        }
        val score = (cap * (1 - loss / 30).coerceIn(0.0, 1.0)).roundToInt()
        return GuessResult(move, if (index < 5) index + 1 else null, loss, classification, score, loss < 5, round.hints, cap, best.move,
            brain.lines(view.fen, 3, 18, jitter = false))
    }
}
