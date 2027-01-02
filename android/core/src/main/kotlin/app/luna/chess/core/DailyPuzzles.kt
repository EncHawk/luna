package app.luna.chess.core

import app.luna.chess.core.model.ThemeTag
import kotlinx.coroutines.flow.StateFlow

/**
 * Follows public Lichess and chess.com accounts: about every hour, also with the app closed, it fetches the games played since the last visit, reviews
 * them with Stockfish and turns the followed player's own mistakes into puzzles. The puzzles are [DeckRepository] cards,
 * graded there, so what was missed comes back and what was solved spaces out, across days and restarts.
 */
interface DailyPuzzles {
    val state: StateFlow<DailyState>

    /** Checks that the account exists, then follows it and starts the first sync. */
    suspend fun follow(site: GameSite, username: String)
    /** Stops fetching; its games, puzzles and memory stay. */
    suspend fun unfollow(player: FollowedPlayer)

    /** Fetches and analyses now. Returns when done; a second call joins the running one. */
    suspend fun sync()
    /** [sync] when the last one is over [SYNC_EVERY_MILLIS] old or left games unfinished; called when the app opens. */
    suspend fun syncIfDue()

    /** Today's puzzles in playing order. It stays the same set all day; solved ones are marked. */
    suspend fun today(): DailySet
    /** What the player's answers say about each theme, weakest first. */
    suspend fun memory(): List<ThemeMemory>

    companion object {
        /** Shorter than the hour between background runs, which Android moves about by some minutes. */
        const val SYNC_EVERY_MILLIS = 40 * 60 * 1000L
        const val PUZZLES_PER_DAY = 12
    }
}

enum class GameSite(val label: String, val source: GameSource) { LICHESS("Lichess", GameSource.LICHESS), CHESSCOM("Chess.com", GameSource.CHESSCOM) }

data class FollowedPlayer(val site: GameSite, val username: String, val lastSyncMillis: Long? = null, /** Why the last fetch failed, in plain words. */ val error: String? = null)

enum class DailyPhase { IDLE, FETCHING, ANALYSING }

data class DailyState(
    val players: List<FollowedPlayer> = emptyList(),
    val phase: DailyPhase = DailyPhase.IDLE,
    /** Games analysed out of the games of this sync. */
    val gamesDone: Int = 0,
    val gamesTotal: Int = 0,
    val lastSyncMillis: Long? = null,
    /** What the last finished sync brought. */
    val newGames: Int = 0,
    val newPuzzles: Int = 0,
    /** Days in a row with at least one puzzle answered, counting today or yesterday. */
    val streakDays: Int = 0,
)

enum class PuzzleReason(val label: String) {
    NEW_GAME("From your latest games"), DUE("Coming back for review"), REPEATED("You made this mistake again"), WEAK_THEME("Your weakest theme"),
}

/** [solved] is null until answered today. */
data class DailyPuzzle(val card: Card, val reason: PuzzleReason, val solved: Boolean? = null)

data class DailySet(val puzzles: List<DailyPuzzle>) {
    val answered: Int get() = puzzles.count { it.solved != null }
    val correct: Int get() = puzzles.count { it.solved == true }
    val next: DailyPuzzle? get() = puzzles.firstOrNull { it.solved == null }
}

/** [mistakes] in real games, and answers in puzzles, for one theme. */
data class ThemeMemory(val tag: ThemeTag, val mistakes: Int, val attempts: Int, val correct: Int, val improving: Boolean?)
