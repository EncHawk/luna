package app.luna.chess.ui.daily

import app.luna.chess.core.CardGrade
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyState
import app.luna.chess.core.ThemeMemory
import app.luna.chess.core.model.Move
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/** The words of the Daily screen, apart from the layout so they can be tested. */
object DailyText {
    private fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    /** What fetching and analysing are doing, or when they last did it. */
    fun sync(s: DailyState, now: Long, zone: ZoneId = ZoneId.systemDefault()): String = when (s.phase) {
        DailyPhase.FETCHING -> "Getting new games…"
        DailyPhase.ANALYSING -> if (s.gamesTotal > 0) "Analysing game ${minOf(s.gamesDone + 1, s.gamesTotal)} of ${s.gamesTotal}" else "Analysing games…"
        DailyPhase.IDLE -> s.players.firstOrNull { it.error != null }?.let { "${it.username}: ${it.error}" } ?: fetched(s.lastSyncMillis, now, zone)
    }

    fun fetched(at: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        if (at == null) return "No games fetched yet"
        val time = Instant.ofEpochMilli(at).atZone(zone)
        return "Games fetched " + when (ChronoUnit.DAYS.between(day(at, zone), day(now, zone))) {
            0L -> "today at ${time.format(DateTimeFormatter.ofPattern("HH:mm"))}"
            1L -> "yesterday"
            else -> "on ${time.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))}"
        }
    }

    fun comesBack(due: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val days = ChronoUnit.DAYS.between(day(now, zone), day(due, zone))
        val minutes = (due - now + 59_999) / 60_000
        return "Comes back " + when {
            minutes <= 1 -> "in a minute"
            minutes < 60 -> "in $minutes minutes"
            days <= 0 -> "later today"
            days == 1L -> "tomorrow"
            else -> "in $days days"
        }
    }

    fun verdict(guess: Move, g: CardGrade): String = when {
        !g.correct -> "${guess.san} is not it. Best is ${g.bestMove.san}."
        guess.uci == g.bestMove.uci -> "${guess.san} is right."
        else -> "${guess.san} is right too. Best is ${g.bestMove.san}."
    }

    fun inTheGame(guess: Move, g: CardGrade): String =
        if (guess.uci == g.playedMove.uci) "You played the same move in the game." else "In the game you played ${g.playedMove.san}."

    fun streak(days: Int): String? = if (days < 1) null else if (days == 1) "1 day" else "$days days in a row"

    fun mistakes(m: ThemeMemory) = "${count(m.mistakes, "mistake")} in your games"

    /** Counts, never percentages: two answers are no statistic. */
    fun answers(m: ThemeMemory): String = when {
        m.attempts == 0 -> "No puzzles answered yet"
        else -> "${m.correct} of ${count(m.attempts, "puzzle")} right · " + when (m.improving) {
            true -> "getting better"
            false -> "not better yet"
            null -> "too early to see a trend"
        }
    }

    fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"
}
