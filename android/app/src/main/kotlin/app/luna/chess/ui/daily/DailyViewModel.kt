package app.luna.chess.ui.daily

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.Card
import app.luna.chess.core.CardGrade
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.DailySet
import app.luna.chess.core.DailyState
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.Hint
import app.luna.chess.core.SocraticSource
import app.luna.chess.core.ThemeMemory
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.di.AppContainer
import app.luna.chess.services.DailyFeed
import app.luna.chess.ui.common.EngineWalk
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class DailyPage { LOADING, FOLLOW, PUZZLE, DONE, EMPTY }

enum class DailySheet { PLAYERS, MEMORY, LUNA }

/** A name being checked with its site. */
data class PlayerKey(val site: GameSite, val username: String) {
    fun matches(p: FollowedPlayer) = p.site == site && p.username.equals(username, ignoreCase = true)
}

data class DailyUi(
    val loading: Boolean = true,
    val loadError: String? = null,
    val daily: DailyState = DailyState(),
    val set: DailySet = DailySet(emptyList()),
    val memory: List<ThemeMemory> = emptyList(),

    val current: DailyPuzzle? = null,
    val view: PositionView? = null,
    /** Oriented once per puzzle: the side to move sits at the bottom. */
    val orientation: Side = Side.WHITE,
    val hints: List<Hint> = emptyList(),
    val hinting: Boolean = false,
    /** The move played on the board, from the moment it is being graded. */
    val guess: Move? = null,
    val grading: Boolean = false,
    val result: CardGrade? = null,
    /** The review of the game this puzzle came from; looked up after the answer. */
    val reviewId: String? = null,
    val error: String? = null,

    val site: GameSite = GameSite.LICHESS,
    val username: String = "",
    val checking: PlayerKey? = null,
    val followError: String? = null,
    /** Nobody is followed (any more), but today's puzzles are wanted. */
    val playAnyway: Boolean = false,

    val sheet: DailySheet? = null,
    val board: BoardPrefs = BoardPrefs(),
) {
    val page: DailyPage
        get() = when {
            loading || loadError != null && set.puzzles.isEmpty() -> DailyPage.LOADING
            daily.players.isEmpty() && !playAnyway -> DailyPage.FOLLOW
            current != null -> DailyPage.PUZZLE
            set.puzzles.isNotEmpty() -> DailyPage.DONE
            else -> DailyPage.EMPTY
        }
    val open: Boolean get() = current != null && result == null && !grading
}

/** Today's puzzles, one after the other: a move on the board is the answer. [now] counts thinking time. */
class DailyViewModel(private val c: AppContainer, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) : ViewModel() {
    private val _state = MutableStateFlow(DailyUi(daily = c.daily.state.value))
    val state: StateFlow<DailyUi> = _state.asStateFlow()
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }
    /** Empty until the answer is graded: before it the arrows would give the answer away. */
    val walk = EngineWalk(c, viewModelScope)

    private val skipped = HashSet<String>()
    private var refreshing: Job? = null
    private var grades = 0
    private var round: String? = null
    private var hintJob: Job? = null

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board) } } }
        viewModelScope.launch {
            var before: DailyState? = null
            c.daily.state.collect { d ->
                // The name is taken: [follow] may go on for as long as the first analysis.
                _state.update { s -> if (s.checking != null && d.players.any(s.checking::matches)) s.copy(daily = d, checking = null, username = "") else s.copy(daily = d) }
                tick()
                // The streak changes with every answer, which refreshes by itself.
                val key = d.copy(streakDays = 0)
                if (key != before) { before = key; refresh() }
            }
        }
    }

    /** Reads today's set again (a new day, a finished game). The puzzle on the board stays until Next. */
    fun refresh() {
        refreshing?.cancel()
        refreshing = viewModelScope.launch {
            var graded: Int
            do {
                graded = grades
                attempt { c.daily.today() }
                    .onSuccess { set -> if (graded == grades) _state.update { it.copy(set = set, loading = false, loadError = null) } }
                    .onFailure { e -> _state.update { it.copy(loading = false, loadError = e.message ?: "Today's puzzles could not be read.") } }
            } while (graded != grades)
            if (_state.value.current == null) show(upNext())
            attempt { c.daily.memory() }.onSuccess { m -> _state.update { it.copy(memory = m) } }
        }
    }

    private fun upNext(): DailyPuzzle? {
        val left = _state.value.set.puzzles.filter { it.solved == null }
        return left.firstOrNull { it.card.id !in skipped } ?: left.firstOrNull().also { skipped.clear() }
    }

    private fun show(puzzle: DailyPuzzle?) {
        hintJob?.cancel(); round = null
        walk.clear()
        chat.position(null)
        val view = puzzle?.let { c.chess.view(it.card.fen) }
        _state.update {
            it.copy(current = puzzle, view = view, orientation = view?.turn ?: Side.WHITE, hints = emptyList(), hinting = false, guess = null, grading = false, result = null, reviewId = null, error = null)
        }
        thought = 0; tick()
    }

    // Thinking time: only while the puzzle is on screen and open, or coming back an hour later would count as an hour's thought.
    private var visible = false
    private var thought = 0L
    private var since: Long? = null

    private fun tick() {
        val t = now()
        since?.let { thought += t - it }
        since = t.takeIf { visible && _state.value.run { page == DailyPage.PUZZLE && open && sheet == null } }
    }

    /** The screen came to the front (perhaps on another day) or left it. */
    fun visible(on: Boolean) {
        if (on == visible) return
        visible = on
        tick()
        if (on) refresh()
    }

    /** The move on the board is the answer. Later calls do nothing, so a double drop is graded once. */
    fun answer(uci: String) {
        val s = _state.value
        val puzzle = s.current ?: return
        if (!s.open) return
        val move = s.view?.legalMoves?.firstOrNull { it.uci == uci } ?: return
        hintJob?.cancel()
        _state.update { it.copy(guess = move, grading = true, hinting = false, error = null) }
        tick()
        viewModelScope.launch {
            attempt { c.deck.grade(puzzle.card.id, uci, elapsedMs = thought, hintsUsed = s.hints.size) }
                .onSuccess { g ->
                    grades++
                    walk.begin(s.view, g.bestMove.uci)
                    _state.update { st ->
                        st.copy(grading = false, result = g, set = DailySet(st.set.puzzles.map { if (it.card.id == puzzle.card.id) it.copy(solved = g.correct) else it }))
                    }
                    refresh()
                    attempt { reviewOf(puzzle.card) }.onSuccess { id -> _state.update { if (it.current?.card?.id == puzzle.card.id) it.copy(reviewId = id) else it } }
                }
                .onFailure { e ->
                    _state.update { it.copy(grading = false, guess = null, error = "Your answer was not saved${e.message?.let { m -> " ($m)" } ?: ""}. Play your move again.") }
                    tick()
                }
        }
    }

    /** A card only knows its players and position, so the game must match on both. */
    private suspend fun reviewOf(card: Card): String? = card.ply?.let { ply ->
        c.reviews.games.value.filter { it.reviewId != null && card.source.startsWith("${it.white} – ${it.black}") }
            .firstOrNull { c.reviews.game(it.id)?.plies?.getOrNull(ply - 1)?.fenBefore == card.fen }?.reviewId
    }

    fun next() {
        val s = _state.value
        if (s.grading) return
        if (s.result == null) s.current?.let { skipped += it.card.id }
        show(upNext())
    }

    /** One of three hints, asked for by the player; each makes the answer count for less. */
    fun hint() {
        val s = _state.value
        if (!s.open || s.hinting || s.hints.size >= MAX_HINTS) return
        _state.update { it.copy(hinting = true, error = null) }
        hintJob = viewModelScope.launch {
            attempt {
                val id = round ?: c.socratic.start(SocraticSource.FromFen(s.current!!.card.fen)).handleId.also { round = it }
                c.socratic.hint(id)
            }
                .onSuccess { h -> _state.update { it.copy(hinting = false, hints = it.hints + h) } }
                .onFailure { e -> _state.update { it.copy(hinting = false, error = e.message ?: "No hint this time.") } }
        }
    }

    fun flip() = _state.update { it.copy(orientation = it.orientation.opposite) }

    fun topic(): LunaTopic? {
        val s = _state.value
        val g = s.result ?: return null
        val guess = s.guess ?: return null
        return LunaTopics.move(guess.san, (s.view ?: return null).turn, Classification.BEST.takeIf { guess.uci == g.bestMove.uci })
    }

    /** Only after the answer: before it Luna would give it away. */
    fun askLuna() {
        val s = _state.value
        if (s.result == null) return
        chat.position(s.current?.card?.fen)
        topic()?.let(chat::ask)
        open(DailySheet.LUNA)
    }

    fun open(sheet: DailySheet?) { _state.update { it.copy(sheet = sheet) }; tick() }

    fun setSite(site: GameSite) = _state.update { it.copy(site = site, followError = null) }
    fun setUsername(name: String) = _state.update { it.copy(username = name, followError = null) }
    fun playAnyway() { _state.update { it.copy(playAnyway = true) }; tick() }

    fun follow() {
        val s = _state.value
        if (s.username.isBlank() || s.checking != null) return
        // A pasted profile link or @name is as good as the name, and a link also says which site it is on.
        val key = try { DailyFeed.parse(s.site, s.username).let { (site, name) -> PlayerKey(site, name) } } catch (e: IllegalArgumentException) {
            _state.update { it.copy(followError = e.message) }
            return
        }
        if (s.daily.players.any(key::matches)) { _state.update { it.copy(followError = "You already follow ${key.username}.") }; return }
        _state.update { it.copy(checking = key, followError = null) }
        viewModelScope.launch {
            attempt { c.daily.follow(key.site, key.username) }
                .onSuccess { _state.update { if (it.checking == key) it.copy(checking = null, username = "") else it } }
                .onFailure { e -> _state.update { if (it.checking == key) it.copy(checking = null, followError = e.message ?: "Could not check that name. Try again.") else it } }
        }
    }

    fun unfollow(player: FollowedPlayer) { viewModelScope.launch { attempt { c.daily.unfollow(player) }.onFailure { e -> _state.update { it.copy(followError = e.message) } } } }

    /** What goes wrong is shown with the player it went wrong for. */
    fun sync() { viewModelScope.launch { attempt { c.daily.sync() } } }

    private suspend fun <T> attempt(work: suspend () -> T): Result<T> =
        try { Result.success(work()) } catch (e: CancellationException) { throw e } catch (t: Throwable) { Result.failure(t) }

    companion object { const val MAX_HINTS = 3 }
}
