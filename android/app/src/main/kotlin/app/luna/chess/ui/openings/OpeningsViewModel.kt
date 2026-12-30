package app.luna.chess.ui.openings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.luna.chess.core.LastMoveRef
import app.luna.chess.core.OpenedChapter
import app.luna.chess.core.PrepExploreEvent
import app.luna.chess.core.PrepExploreOptions
import app.luna.chess.core.PrepMemory
import app.luna.chess.core.PrepVariation
import app.luna.chess.core.TheoryView
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import app.luna.chess.core.tree.MoveNode
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.common.BestMoves
import app.luna.chess.ui.common.EngineWalk
import app.luna.chess.ui.luna.LunaChat
import app.luna.chess.ui.luna.LunaPosition
import app.luna.chess.ui.luna.LunaTopic
import app.luna.chess.ui.luna.LunaTopics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Openings tab: a home page to pick, search and organise openings, and one open chapter on the board. The chapter's
 * moves live in a [ChapterEditor]; everything that arrives later is matched to a position by its path, never by node id.
 */
class OpeningsViewModel(private val c: AppContainer, private val saved: SavedStateHandle) : ViewModel() {
    private val prep get() = c.openings
    private val _state = MutableStateFlow(
        OpeningsState(
            tab = saved.get<String>(TAB)?.let(HomeTab::valueOf) ?: HomeTab.OPENINGS,
            side = saved.get<String>(SIDE)?.let(Side::valueOf) ?: Side.WHITE,
            board = c.settings.settings.value.board,
        ),
    )
    val state: StateFlow<OpeningsState> = _state.asStateFlow()
    val live = LiveAnalysis(c, viewModelScope)
    val walk = EngineWalk(c, viewModelScope)
    val chat = LunaChat(c.luna, viewModelScope) { c.settings.settings.value.humanRating }

    private var editor: ChapterEditor? = null
    private var opening: Job? = null
    private var exploring: Job? = null
    private var searchJob: Job? = null
    private var bookJob: Job? = null
    private var lookupJob: Job? = null
    /** Moves are judged one after another, in the order they were played. */
    private val judging = Mutex()
    private val books = HashMap<String, TheoryView>()

    init {
        viewModelScope.launch { c.settings.settings.collect { s -> _state.update { it.copy(board = s.board) } } }
        viewModelScope.launch { c.settings.settings.map { it.depth to it.multiPv }.distinctUntilChanged().collect { live.restart() } }
        viewModelScope.launch { prep.studies.collect { list -> _state.update { it.copy(studies = list) } } }
        viewModelScope.launch { prep.weakSpots.collect { list -> _state.update { it.copy(weakSpots = list) } } }
        viewModelScope.launch { live.state.collect { walkOn() } }
        viewModelScope.launch { walk.state.map { it.view }.distinctUntilChanged().collect { onBoard() } }
        loadStarters()
        saved.get<String>(CHAPTER)?.let { id -> open("chapter") { OpenedChapter(id, saved.get<String>(PATH)?.split(' ')?.filter(String::isNotEmpty) ?: trunk(id)) } }
    }

    /** Runs [block]; a failure becomes one readable sentence. */
    private fun work(onError: (String) -> Unit = { e -> _state.update { it.copy(error = e) } }, block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            onError(t.message ?: "Something went wrong.")
        }
    }

    private fun chapter(change: (ChapterUi) -> ChapterUi) = _state.update { s -> s.copy(chapter = s.chapter?.let(change)) }
    /** The same for a chapter that may have been closed since. */
    private fun chapterIf(id: String, change: (ChapterUi) -> ChapterUi) = chapter { if (it.chapter.id == id) change(it) else it }

    // ---- Home ----------------------------------------------------------------------------

    fun loadStarters() {
        _state.update { it.copy(startersError = null) }
        work({ e -> _state.update { it.copy(startersError = e) } }) { val list = prep.starters(); _state.update { it.copy(starters = list) } }
    }

    fun showTab(tab: HomeTab) { saved[TAB] = tab.name; _state.update { it.copy(tab = tab, error = null) } }
    fun setSide(side: Side) { saved[SIDE] = side.name; _state.update { it.copy(side = side) } }

    fun setQuery(text: String) {
        searchJob?.cancel()
        _state.update { it.copy(query = text, results = if (text.isBlank()) emptyList() else null) }
        if (text.isBlank()) return
        searchJob = work({ e -> _state.update { it.copy(results = emptyList(), error = e) } }) {
            delay(SETTLE)
            val found = prep.search(text.trim())
            _state.update { it.copy(results = found) }
        }
    }

    fun openStarter(label: String) = open(label) { prep.openStarter(label) }
    fun addOpening(id: String, name: String) { val side = _state.value.side; open(name) { prep.addOpening(id, side) } }
    fun openChapter(id: String) = open(id) { OpenedChapter(id, trunk(id)) }
    fun openAt(at: OpenedChapter) {
        if (editor?.shown?.id == at.chapterId) editor?.shown?.tree?.let { select(it.nearest(at.path)) } else open(at.chapterId) { at }
    }

    /** Where a chapter opens: past the moves every line shares, but not deep into a single line. */
    private suspend fun trunk(id: String): List<String> {
        editor?.settled()
        val tree = prep.chapter(id)?.tree ?: return emptyList()
        var at = tree.node(MoveTree.ROOT)
        val out = ArrayList<String>()
        while (at.children.size == 1 && out.size < TRUNK) { at = tree.node(at.children.first()); out += at.uci }
        return out
    }

    fun openSheet(sheet: HomeSheet?) = _state.update { it.copy(sheet = sheet, sheetError = null) }

    /** Runs what a form asked for and opens the chapter it returns; the form stays open with the reason when it fails. */
    private fun submit(label: String, block: suspend () -> String?) {
        if (_state.value.busy != null) return
        _state.update { it.copy(busy = label, sheetError = null) }
        work({ e -> _state.update { it.copy(busy = null, sheetError = e) } }) {
            val made = block()
            _state.update { it.copy(busy = null, sheet = null) }
            made?.let(::openChapter)
        }
    }

    fun createStudy(title: String) = submit("study") { prep.createStudy(title.trim()); null }
    fun renameStudy(id: String, title: String) = submit("study") { prep.renameStudy(id, title.trim()); null }
    fun deleteStudy(id: String) = submit("study") { prep.deleteStudy(id); null }

    /** Without a [studyId] the chapter goes into a new study. */
    fun createChapter(studyId: String?, title: String, side: Side?) = submit("chapter") {
        inStudy(studyId, NEW_STUDY) { prep.createChapter(it, title.trim(), side) }
    }

    fun importPgn(studyId: String?, pgn: String, side: Side?) = submit("import") {
        val ids = inStudy(studyId, IMPORT_STUDY) { prep.importPgn(it, pgn, side) }
        if (ids.size != 1) { showTab(HomeTab.CHAPTERS); say("${ids.size} chapters added.") }
        ids.singleOrNull()
    }

    private suspend fun <T> inStudy(studyId: String?, title: String, block: suspend (String) -> T): T {
        if (studyId != null) return block(studyId)
        val made = _state.value.studies.firstOrNull { it.title == title }?.id
        val id = made ?: prep.createStudy(title)
        try {
            return block(id)
        } catch (t: Throwable) {
            if (made == null) prep.deleteStudy(id)
            throw t
        }
    }

    fun scanGames() {
        if (_state.value.scanning) return
        _state.update { it.copy(scanning = true, scanNote = null) }
        work({ e -> _state.update { it.copy(scanning = false, scanNote = e) } }) {
            val r = prep.scanGames()
            val skipped = if (r.skippedUnknownSide > 0) " ${r.skippedUnknownSide} skipped: Luna does not know which side you played." else ""
            val note = if (r.games == 0 && r.skippedUnknownSide == 0) "No games on this phone yet. Import some in Games." else "Checked ${count(r.games, "game")}, ${count(r.remembered, "new move")} remembered.$skipped"
            _state.update { it.copy(scanning = false, scanNote = note) }
        }
    }

    private fun say(text: String) = _state.update { it.copy(message = text) }
    fun messageShown() = _state.update { it.copy(message = null) }
    fun clearError() = _state.update { it.copy(error = null) }

    // ---- Opening and closing a chapter ----------------------------------------------------

    /** The latest wish wins; asking for the same thing twice makes only one chapter. */
    private fun open(label: String, find: suspend () -> OpenedChapter) {
        if (_state.value.busy == label && opening?.isActive == true) return
        opening?.cancel()
        val before = editor
        _state.update { it.copy(busy = label, error = null) }
        opening = work({ e -> _state.update { it.copy(busy = null, error = e) } }) {
            before?.settled()
            val at = find()
            val loaded = prep.chapter(at.chapterId) ?: throw IllegalStateException("That chapter no longer exists.")
            release()
            val opened = ChapterEditor(prep, viewModelScope, loaded, ::onEdited) { from, problem -> if (from === editor) chapter { it.copy(problem = problem) } }
            editor = opened
            val section = saved.get<String>(SECTION) ?: ChapterSections.BOOK
            val flipped = saved.get<String>(CHAPTER) == loaded.id && saved.get<Boolean>(FLIPPED) == true
            saved[CHAPTER] = loaded.id; saved[FLIPPED] = flipped
            val current = loaded.tree.nearest(at.path)
            _state.update { it.copy(busy = null, sheet = null, chapter = ChapterUi(loaded, current, viewOf(loaded.tree, current), flipped = flipped, section = section)) }
            select(current)
        }
    }

    /** Lets go of the open chapter; its last changes are still being stored. */
    private fun release() {
        exploring?.cancel(); lookupJob?.cancel(); bookJob?.cancel()
        editor = null
        walk.clear(); live.stop(); chat.position(null)
    }

    fun closeChapter(tab: HomeTab? = null) {
        val left = shut() ?: return
        tab?.let(::showTab)
        work {
            if (!left.settled()) { left.save(); if (!left.settled()) _state.update { it.copy(error = "The last changes to ${left.shown.title} could not be saved.") } }
        }
    }

    private fun shut(): ChapterEditor? {
        val left = editor
        opening?.cancel(); opening = null
        release()
        saved[CHAPTER] = null; saved[PATH] = null; saved[FLIPPED] = null
        _state.update { it.copy(chapter = null, busy = null) }
        return left
    }

    fun deleteChapter() {
        val doomed = shut() ?: return
        work { doomed.settled(); prep.deleteChapter(doomed.shown.id); say("${doomed.shown.title} deleted.") }
    }

    /** Drops what could not be saved and shows the stored chapter. */
    fun reopen() { val ch = _state.value.chapter ?: return; open("again") { OpenedChapter(ch.chapter.id, ch.path) } }
    fun saveAgain() { editor?.save() }

    // ---- The board -----------------------------------------------------------------------

    private fun viewOf(tree: MoveTree, id: Int): PositionView = c.chess.view(tree.fenAt(id)).copy(lastMove = if (id == MoveTree.ROOT) null else moveOf(tree.node(id)))
    private fun moveOf(n: MoveNode) = Move(n.uci, n.san, Squares.parse(n.uci.substring(0, 2))!!, Squares.parse(n.uci.substring(2, 4))!!)

    private fun onEdited(from: ChapterEditor) {
        if (from !== editor) return
        val before = _state.value.chapter ?: return
        val current = from.shown.tree.nearest(before.path)
        chapter { it.copy(chapter = from.shown, current = current) }
        if (from.shown.tree.fenAt(current) != before.node.fen) select(current) else refreshLookups()
    }

    /** Puts a position of the chapter on the board and leaves Stockfish's line. */
    private fun select(id: Int) {
        val ch = _state.value.chapter ?: return
        val tree = ch.tree
        val sans = tree.path(id).map { tree.node(it).san }
        chapter { it.copy(current = id, view = viewOf(tree, id), wantsBest = false, opening = if (tree.rootFen == c.chess.startFen) c.chess.opening(sans) else null) }
        saved[PATH] = tree.uciPath(id).joinToString(" ")
        walk.clear()
        onBoard()
        refreshLookups()
    }

    /** What is on the board changed, in the chapter or on Stockfish's line. */
    private fun onBoard() {
        val ch = _state.value.chapter ?: return
        val w = walk.state.value
        val tree = if (w.away) w.tree!! else ch.tree
        val id = if (w.away) w.current else ch.current
        val parent = tree.parentOf(id)?.let(tree::fenAt)
        chat.position(tree.fenAt(id), parent?.let { LastMoveRef(it, tree.node(id).uci) })
        // The walk searches for itself; two searches at once would only slow both down.
        if (w.away) live.stop() else live.show(ch.view, parent?.let { c.chess.view(it).fen })
        loadBook(tree.fenAt(id))
    }

    fun retryBook() { _state.value.chapter?.let { loadBook(walk.state.value.view?.fen ?: it.node.fen) } }

    private fun loadBook(fen: String) {
        bookJob?.cancel()
        val known = books[fen]
        chapter { it.copy(book = known, bookError = null) }
        if (known == null) bookJob = work({ e -> chapter { it.copy(bookError = e) } }) {
            val found = prep.theory(fen)
            books[fen] = found
            chapter { it.copy(book = found) }
        }
    }

    fun goTo(id: Int) { if (_state.value.chapter?.tree?.nodes?.containsKey(id) == true) select(id) }
    fun goToPath(path: List<String>) { _state.value.chapter?.let { select(it.tree.nearest(path)) } }

    /** A move made by the player: it joins the chapter, is saved, and is then judged. */
    fun play(uci: String) {
        val ch = _state.value.chapter ?: return
        val at = editor ?: return
        if (walk.state.value.away) return
        val move = c.chess.play(ch.view.fen, uci)?.lastMove ?: return
        val path = ch.path + move.uci
        if (ch.tree.child(ch.current, move.uci) == null) at.edit(lineChange(replay(ch.tree.rootFen, path)))
        goToPath(path)
        judge(at, ch.path, move.uci)
    }

    private fun replay(from: String, path: List<String>): List<PositionView> {
        val out = ArrayList<PositionView>()
        for (uci in path) out += c.chess.play(out.lastOrNull()?.fen ?: from, uci) ?: break
        return out
    }

    private fun judge(at: ChapterEditor, before: List<String>, uci: String) {
        val id = at.shown.id
        fun verdict(v: Verdict?) = chapterIf(id) { it.copy(verdicts = if (v == null) it.verdicts - setOf(before + uci) else it.verdicts + ((before + uci) to v)) }
        verdict(Verdict.Checking)
        work({ e -> verdict(Verdict.Failed(e)) }) {
            judging.withLock { verdict(if (at.settled()) Verdict.Judged(prep.record(id, before, uci)) else null) }
        }
    }

    /** Judges the move on the board again, after the engine was not available. */
    fun judgeAgain() {
        val ch = _state.value.chapter ?: return
        if (!ch.atRoot && ch.verdict != Verdict.Checking) editor?.let { judge(it, ch.path.dropLast(1), ch.node.uci) }
    }

    /** One ply back or forward: through the chapter, then along Stockfish's best moves, which are not saved. */
    fun step(delta: Int) {
        val ch = _state.value.chapter ?: return
        if (walk.state.value.away) { walk.step(delta); return }
        val target = if (delta < 0) ch.tree.parentOf(ch.current) else ch.node.children.firstOrNull()
        when {
            target != null -> select(target)
            delta > 0 && ch.canNext(live.state.value, walk.state.value) -> {
                if (!live.state.value.searching && live.state.value.lines.isEmpty()) live.restart()
                chapter { it.copy(wantsBest = true) }
                walkOn()
            }
            else -> chapter { it.copy(wantsBest = false) }
        }
    }

    /** Leaves the chapter's last move for Stockfish's line, once the search is no longer a shallow guess. */
    private fun walkOn() {
        val ch = _state.value.chapter?.takeIf { it.wantsBest } ?: return
        val a = live.state.value
        if (a.searching && (a.depth ?: 0) < BestMoves.DEPTH) return
        chapter { it.copy(wantsBest = false) }
        val best = a.lines.firstOrNull() ?: return
        walk.begin(ch.view, best.move.uci, a.lines)
        walk.step(1)
    }

    fun toStart() = select(MoveTree.ROOT)
    fun toEnd() {
        val ch = _state.value.chapter ?: return
        if (walk.state.value.away) walk.toEnd() else select(ch.tree.continuation(ch.current).lastOrNull() ?: ch.current)
    }

    /** Stockfish's moves so far become part of the chapter; they are its choice, so they are not judged. */
    fun keepWalk() {
        val ch = _state.value.chapter ?: return
        val w = walk.state.value.takeIf { it.away } ?: return
        val line = w.tree!!.uciPath(w.current)
        addLine(ch.path, line, line.size)
    }

    fun addVariation(at: List<String>, v: PrepVariation) = addLine(at, v.uci, 1)

    private fun addLine(at: List<String>, line: List<String>, goOn: Int) {
        val ch = _state.value.chapter ?: return
        editor?.edit(lineChange(replay(ch.tree.rootFen, at + line)))
        goToPath(at + line.take(goOn))
        say("Added to ${ch.chapter.title}.")
    }

    fun flip() { chapter { it.copy(flipped = !it.flipped) }; saved[FLIPPED] = _state.value.chapter?.flipped }

    // ---- Notes and the chapter itself ------------------------------------------------------

    private fun changeHere(change: MoveTree.(Int) -> MoveTree) { val ch = _state.value.chapter ?: return; if (!ch.atRoot) editor?.edit(treeChange(ch.path, change)) }

    fun setComment(text: String) = changeHere { withComment(it, text) }
    fun promote() = changeHere { promote(it) }
    fun deleteFromHere() { changeHere { deleteFrom(it).first }; openChapterSheet(null) }

    fun toggleNag(nag: Nag) {
        val on = nag !in (_state.value.chapter ?: return).node.nags
        changeHere { if ((nag in node(it).nags) != on) toggleNag(it, nag) else this }
    }

    fun rename(title: String) { title.trim().takeIf { it.isNotEmpty() }?.let { t -> editor?.edit { it.copy(title = t) } }; openChapterSheet(null) }
    fun setChapterSide(side: Side?) {
        chapter { it.copy(flipped = false) }; saved[FLIPPED] = false
        editor?.edit { it.copy(side = side) }
        openChapterSheet(null)
    }

    fun openChapterSheet(sheet: ChapterSheet?) = chapter { it.copy(sheet = sheet) }

    fun sharePgn() {
        val at = editor ?: return
        work({ say(it) }) {
            at.settled()
            val pgn = prep.exportPgn(at.shown.id)
            chapterIf(at.shown.id) { it.copy(pgn = pgn, sheet = ChapterSheet.PGN) }
        }
    }

    fun toggleSection(id: String) {
        chapter { it.copy(section = if (it.section == id) null else id) }
        saved[SECTION] = _state.value.chapter?.section
        refreshLookups()
    }

    fun openSpot(spot: PrepMemory) { spot.at?.let(::openAt) }

    // ---- Explore ---------------------------------------------------------------------------

    /** Book and saved lines from here, and other ways to this position. Only looked up while they can be seen. */
    private fun refreshLookups() {
        lookupJob?.cancel()
        val ch = _state.value.chapter ?: return
        if (ch.section != ChapterSections.EXPLORE) return
        val at = editor ?: return
        val path = ch.path
        chapter { it.copy(lookups = it.lookups.copy(loading = true, error = null)) }
        lookupJob = work({ e -> chapter { it.copy(lookups = LookupsUi(error = e)) } }) {
            delay(SETTLE)
            at.settled()
            val variations = prep.variations(ch.chapter.id, path)
            val shared = prep.sharedPositions(ch.chapter.id, path)
            chapter { it.copy(lookups = LookupsUi(false, variations, shared)) }
        }
    }

    fun retryLookups() = refreshLookups()
    fun setPositions(n: Int) = chapter { it.copy(positions = n) }

    fun explore() {
        val at = editor ?: return
        val ch = _state.value.chapter ?: return
        if (exploring?.isActive == true) return
        val id = ch.chapter.id
        fun show(change: (ExploreUi) -> ExploreUi) = chapterIf(id) { it.copy(explore = change(it.explore)) }
        show { ExploreUi(running = true, total = ch.positions) }
        exploring = work({ e -> show { it.copy(running = false, error = e) } }) {
            check(at.settled()) { "Save the chapter first." }
            prep.explore(id, ch.path, PrepExploreOptions(maxPositions = ch.positions)).collect { e ->
                when (e) {
                    is PrepExploreEvent.Progress -> show { it.copy(done = e.done, total = e.total, depth = e.depth) }
                    is PrepExploreEvent.Found -> {
                        at.adopt(e.chapter)
                        val tree = e.chapter.tree
                        val sans = tree.find(e.path)?.let(tree::path).orEmpty().map { tree.node(it).san }
                        show { it.copy(found = it.found + FoundLine(e.path, sans, e.insights)) }
                    }
                }
            }
            show { it.copy(running = false, note = if (it.found.isEmpty()) "Nothing new from here." else "Done. ${count(it.found.size, "position")} added to this chapter.") }
        }
    }

    fun stopExploring() {
        val job = exploring?.takeIf { it.isActive } ?: return
        val at = editor
        job.cancel()
        chapter { it.copy(explore = it.explore.copy(running = false, note = "Stopped. What was found is saved.")) }
        // The last position may have been stored without being reported any more.
        if (at != null) work { job.join(); prep.chapter(at.shown.id)?.let(at::adopt) }
    }

    // ---- Luna ----------------------------------------------------------------------------

    fun topic(): LunaTopic? {
        val ch = _state.value.chapter ?: return null
        if (walk.state.value.away) return null
        val parent = ch.tree.parentOf(ch.current) ?: return null
        val before = ch.tree.parentOf(parent)?.let { LastMoveRef(ch.tree.fenAt(it), ch.tree.node(parent).uci) }
        return LunaTopics.move(ch.node.san, ch.node.side, (ch.verdict as? Verdict.Judged)?.seen?.classification, LunaPosition(ch.tree.fenAt(parent), before))
    }

    /** The badge on the last-moved piece: open the chat and ask about that move. */
    fun explainFromBadge() { openChapterSheet(ChapterSheet.LUNA); topic()?.let(chat::ask) }

    companion object {
        private const val CHAPTER = "chapterId"
        private const val PATH = "path"
        private const val FLIPPED = "flipped"
        private const val SECTION = "section"
        private const val TAB = "tab"
        private const val SIDE = "side"
        private const val SETTLE = 250L
        private const val TRUNK = 6

        fun count(n: Int, noun: String) = "$n $noun${if (n == 1) "" else "s"}"
    }
}
