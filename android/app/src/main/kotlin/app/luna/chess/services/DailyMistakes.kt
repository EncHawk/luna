package app.luna.chess.services

import app.luna.chess.coach.WinProb
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.analysis.Probes
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.facts.Classification
import app.luna.chess.coach.facts.Classify
import app.luna.chess.coach.training.Deck
import app.luna.chess.coach.training.ReviewedPly
import app.luna.chess.core.model.Side
import app.luna.chess.data.store.CardSource
import app.luna.chess.data.store.DailyMistake

/**
 * Finds a player's own mistakes in a finished review. The review is quick and has one line, so every candidate is
 * searched again deeper and with several lines before Luna calls it a mistake or makes a puzzle of it.
 */
class DailyMistakes(private val reviews: LocalReviews, private val searches: Searches) {
    /** Largest first. [known] picks the positions that are cards already: repeats are looked for in the whole game. */
    suspend fun find(reviewId: String, side: Side, quick: Boolean, known: suspend (List<String>) -> Set<String>): List<DailyMistake> {
        val (review, plies) = reviews.reviewed(reviewId)
        val mine = plies.filter { it.color == side.color() && it.isMistake && matters(verdict(it, it.analysis, it.afterAnalysis)) }.sortedByDescending { it.loss }
        val cards = known(mine.map { DailyRules.cardFen(it.fenBefore) })
        val out = ArrayList<DailyMistake>()
        var searched = 0
        for (ply in mine) {
            if (DailyRules.cardFen(ply.fenBefore) !in cards && searched++ >= DailyRules.CONFIRMED_PER_GAME) continue
            val sure = confirm(ply, if (quick) DailyRules.QUICK_CONFIRM_DEPTH else DailyRules.CONFIRM_DEPTH) ?: continue
            val probes = Probes(searches.threatBefore(sure.fenBefore, sure.analysis), ProbeResult("after", skipped = "not_requested", real = false))
            val c = Deck.cardsFromPlies(review.gameId, listOf(sure), null, mapOf(sure.ply to probes)).single()
            if (c.playedUci in c.accepted) continue
            out += DailyMistake(CardSource(c.fen, c.bestUci, c.accepted, c.playedUci, c.tags, c.phase, c.gameId, c.ply), sure.loss, puzzle = hasAnswer(sure))
        }
        out.sortByDescending { it.loss }
        val puzzles = out.filter { it.puzzle && it.source.fen !in cards }.take(DailyRules.PUZZLES_PER_GAME).toSet()
        return out.map { if (it in puzzles) it else it.copy(puzzle = false) }
    }

    private fun verdict(ply: ReviewedPly, before: AnalysisResult, after: AnalysisResult) = Classify.classifyAnalysis(before, after, ply.move, ply.color)

    private fun matters(c: Classification) = DailyRules.matters(c.winBefore, c.winAfter)

    /** The same ply with a proper search, or null when the mistake does not hold up. */
    private suspend fun confirm(ply: ReviewedPly, depth: Int): ReviewedPly? {
        val before = ply.analysis.takeIf { it.depth >= depth && it.multipv >= DailyRules.CONFIRM_LINES } ?: searches.review(ply.fenBefore, depth, DailyRules.CONFIRM_LINES)
        val after = ply.afterAnalysis.takeIf { it.depth >= depth || it.terminal != null } ?: searches.review(Position.fromStrictFen(ply.fenBefore).play(ply.uci).fen(), depth, 1)
        val c = verdict(ply, before, after)
        return ply.copy(bestMove = before.lines.first().move, loss = c.loss, classification = c.classification, flags = c.flags, analysis = before, afterAnalysis = after)
            .takeIf { it.isMistake && matters(c) }
    }

    /** False when so many moves are about equally good that picking one would be a guess. */
    private fun hasAnswer(ply: ReviewedPly): Boolean {
        val wins = ply.analysis.lines.map { WinProb.forSide(it.score, ply.color).winPct }
        return wins.count { wins.first() - it <= DailyRules.NEAR_EQUAL } < DailyRules.CONFIRM_LINES
    }
}
