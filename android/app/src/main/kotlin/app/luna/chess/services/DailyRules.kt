package app.luna.chess.services

import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.training.Schedule
import app.luna.chess.coach.training.Sm2
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ThemeMemory
import app.luna.chess.data.store.CardSchedule
import app.luna.chess.data.store.Codes
import app.luna.chess.data.store.DailyAnswer
import app.luna.chess.data.store.DailyCard
import app.luna.chess.data.store.DailyPick
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Every number and choice behind the daily puzzles, in one place and without side effects. */
object DailyRules {
    // ---- Fetching ----
    /** The first sync takes only the latest games, so the first puzzles are there within minutes. */
    const val FIRST_GAMES = 10
    /** Shared by the followed accounts; the rest waits for the next sync. */
    const val GAMES_PER_SYNC = 20
    const val MIN_GAMES_PER_PLAYER = 5
    /** Shorter games were aborted or thrown away. */
    const val MIN_PLIES = 10
    const val MAX_ATTEMPTS = 3
    /** How long an account that is gone is left alone. */
    const val GONE_MILLIS = 20 * 60 * 60 * 1000L

    // ---- Searching. The whole game quickly on one line, then only the player's mistakes properly. ----
    const val REVIEW_DEPTH = 12
    const val QUICK_REVIEW_DEPTH = 10
    const val CONFIRM_DEPTH = 16
    const val QUICK_CONFIRM_DEPTH = 14
    const val CONFIRM_LINES = 3
    /** The sync's own reviews are kept for this many games; older games can be reviewed again. */
    const val KEPT_REVIEWS = 40

    // ---- Which mistakes become puzzles (win percentages from the player's side) ----
    const val PUZZLES_PER_GAME = 3
    /** Mistakes searched properly per game, largest first. */
    const val CONFIRMED_PER_GAME = 6
    /** Already lost before the move: nothing to learn from what came next. */
    const val LOST_BELOW = 20.0
    /** Still winning easily after it: the mistake changed nothing. */
    const val WINNING_ABOVE = 80.0
    /** When all [CONFIRM_LINES] best moves are this close, no single move is the answer. */
    const val NEAR_EQUAL = 5.0

    // ---- Today's set ----
    /** Places kept for repeated mistakes and new games when many reviews are due. */
    const val MIN_FRESH = 4
    /** Extra puzzles of the weakest theme on a quiet day. */
    const val MAX_WEAK = 6
    /** A card is not taken early sooner than this after its last answer. */
    const val EARLY_AFTER_DAYS = 3

    // ---- Memory ----
    /** Answers on a theme before a trend is claimed, and the change in accuracy that counts as one. */
    const val TREND_ANSWERS = 8
    const val TREND_CHANGE = 0.1

    private const val DAY = 86_400_000L
    private const val WRONG = 1

    fun matters(winBefore: Double, winAfter: Double): Boolean = winBefore >= LOST_BELOW && winAfter < WINNING_ABOVE

    /** The FEN a card is filed under (see Deck.cardsFromPlies): clocks do not make another position. */
    fun cardFen(fen: String): String = Position.fromStrictFen(fen).fen().split(" ").take(4).joinToString(" ") + " 0 1"

    /** A learned mistake that was made again: a wrong answer in SM-2's terms, but due at once. */
    fun lapse(s: CardSchedule, now: Long): CardSchedule =
        Sm2.schedule(Schedule(s.dueAt, s.intervalDays, s.ease, s.reps, s.lapses, s.lastQuality), WRONG, now).let {
            CardSchedule(now, it.intervalDays, it.ease, it.reps, it.lapses, it.lastQuality)
        }

    private val DailyCard.isNew get() = card.schedule.lastQuality == null
    private val DailyCard.repeated get() = repeatedAt.let { it != null && it > (lastGradedAt ?: 0) }

    /** The part of a stored set to show: answered puzzles, and those the deck would accept an answer to now. */
    fun playable(set: List<String>, cards: Map<String, DailyCard>, answered: Set<String>, now: Long, newLeft: Int): List<String> {
        var left = newLeft
        return set.filter { id ->
            val c = cards[id]
            when {
                c == null -> false
                id in answered -> true
                c.card.schedule.dueAt > now -> false
                else -> !c.isNew || left-- > 0
            }
        }
    }

    /**
     * Puzzles to add to a day, in playing order: due reviews, repeated mistakes, new ones from the latest games, then
     * the weakest theme. Cards due later today count as due: the deck counts in days, and a player who comes a little
     * earlier than yesterday should still find them.
     */
    fun pick(cards: List<DailyCard>, taken: Set<String>, answered: Set<String>, room: Int, newLeft: Int, weakLeft: Int, weakest: String?, now: Long, dayEnd: Long): List<DailyPick> {
        val free = cards.filter { it.card.id !in taken && it.card.id !in answered }
        val today = free.filter { it.card.schedule.dueAt < dayEnd }
        val due = today.filter { !it.isNew && !it.repeated }.sortedWith(compareBy({ it.card.schedule.dueAt }, { it.card.id }))
        var left = newLeft
        val fresh = (today.filter { it.repeated }.sortedWith(compareByDescending<DailyCard> { it.repeatedAt }.thenBy { it.card.id }) +
            today.filter { it.isNew && !it.repeated && it.playedAt != null }.sortedWith(compareByDescending<DailyCard> { it.playedAt }.thenByDescending { it.loss }.thenBy { it.card.id }))
            .filter { !it.isNew || left-- > 0 }
        val out = ArrayList<DailyPick>()
        due.take(room - minOf(MIN_FRESH, fresh.size, room)).mapTo(out) { DailyPick(it.card.id, PuzzleReason.DUE.name) }
        fresh.take(room - out.size).mapTo(out) { DailyPick(it.card.id, (if (it.repeated) PuzzleReason.REPEATED else PuzzleReason.NEW_GAME).name) }
        if (weakest != null) {
            val theme = free.filter { weakest in it.card.source.tags }
            val made = theme.filter { it.isNew && it.playedAt == null && it.card.schedule.dueAt < dayEnd && left-- > 0 }.map { DailyPick(it.card.id, PuzzleReason.WEAK_THEME.name) }
            // Taken early, a card has only proved itself for the days that really passed, so its interval shrinks to them.
            val early = theme.filter { !it.isNew && it.card.schedule.dueAt >= dayEnd && it.lastGradedAt != null && now - it.lastGradedAt!! >= EARLY_AFTER_DAYS * DAY }
                .sortedWith(compareBy({ it.card.schedule.ease }, { it.card.schedule.dueAt }, { it.card.id }))
                .map { DailyPick(it.card.id, PuzzleReason.WEAK_THEME.name, ((now - it.lastGradedAt!!) / DAY).toInt().coerceIn(1, maxOf(1, it.card.schedule.intervalDays))) }
            out += (made + early).take(minOf(room - out.size, weakLeft).coerceAtLeast(0))
        }
        return out
    }

    /** One line per theme that ever came up, weakest first: often made in games and seldom solved. */
    fun memory(mistakes: List<List<String>>, answers: List<DailyAnswer>): List<ThemeMemory> = Codes.THEME_TAGS.mapNotNull { code ->
        val made = mistakes.count { code in it }
        val given = answers.filter { code in it.tags }
        val correct = given.count { it.correct }
        val tag = Codes.tag(code)
        if (tag == null || made == 0 && given.isEmpty()) null
        else ThemeMemory(tag, made, given.size, correct, improving(given)) to weakness(made, given.size, correct)
    }.sortedByDescending { it.second }.map { it.first }

    /** The chance to miss it (with one right and one wrong answer assumed) times how often it came up wrong. */
    private fun weakness(made: Int, attempts: Int, correct: Int): Double = (attempts - correct + 1.0) / (attempts + 2) * (made + attempts - correct)

    /** The later half of the answers against the earlier; null with few answers or no clear change. */
    private fun improving(given: List<DailyAnswer>): Boolean? {
        if (given.size < TREND_ANSWERS) return null
        fun rate(l: List<DailyAnswer>) = l.count { it.correct }.toDouble() / l.size
        val change = rate(given.drop(given.size / 2)) - rate(given.take(given.size / 2))
        return if (change >= TREND_CHANGE) true else if (change <= -TREND_CHANGE) false else null
    }

    fun day(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    fun startOf(day: LocalDate, zone: ZoneId): Long = day.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Local days in a row with an answer, ending today or yesterday. */
    fun streak(answeredAt: List<Long>, now: Long, zone: ZoneId): Int {
        val days = answeredAt.mapTo(HashSet()) { day(it, zone) }
        val today = day(now, zone)
        var d = if (today in days) today else today.minusDays(1)
        var n = 0
        while (d in days) { n++; d = d.minusDays(1) }
        return n
    }

    fun isDue(lastSync: Long?, waitUntil: Long?, retryAt: Long?, now: Long): Boolean =
        now >= maxOf(waitUntil ?: 0, retryAt ?: 0) && (lastSync == null || now - lastSync >= DailyPuzzles.SYNC_EVERY_MILLIS || lastSync > now)
}
