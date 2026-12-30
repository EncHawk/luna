package app.luna.chess.services

import app.luna.chess.coach.LunaError
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.prep.Book
import app.luna.chess.coach.prep.Chapter
import app.luna.chess.coach.prep.Exploration
import app.luna.chess.coach.prep.ExploreOptions
import app.luna.chess.coach.prep.Explored
import app.luna.chess.coach.prep.Explorer
import app.luna.chess.coach.prep.Memories
import app.luna.chess.coach.prep.Observation
import app.luna.chess.coach.prep.PrepBranch
import app.luna.chess.coach.prep.PrepFen
import app.luna.chess.coach.prep.PrepFlags
import app.luna.chess.coach.prep.PrepInsight
import app.luna.chess.coach.prep.PrepTrees
import app.luna.chess.coach.prep.Repertoire
import app.luna.chess.coach.prep.Starters
import app.luna.chess.coach.prep.Transpositions
import app.luna.chess.coach.prep.Variations
import app.luna.chess.core.Game
import app.luna.chess.core.OpenedChapter
import app.luna.chess.core.OpeningLine
import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.OpeningStarter
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepChapterInfo
import app.luna.chess.core.PrepConflictException
import app.luna.chess.core.PrepExploreEvent
import app.luna.chess.core.PrepExploreOptions
import app.luna.chess.core.PrepMemory
import app.luna.chess.core.PrepObservation
import app.luna.chess.core.PrepScan
import app.luna.chess.core.PrepSource
import app.luna.chess.core.PrepStudy
import app.luna.chess.core.PrepVariation
import app.luna.chess.core.SharedPosition
import app.luna.chess.core.TheoryMove
import app.luna.chess.core.TheoryView
import app.luna.chess.core.VariationGroup
import app.luna.chess.core.model.Side
import app.luna.chess.data.json.Json
import app.luna.chess.data.store.GamesStore
import app.luna.chess.data.store.PrepStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The opening studio in SQLite (port of server/http/prep-routes.ts and prep-memory-routes.ts). The book and the lists
 * are read off the main thread when a screen first asks for them. Searches run behind whatever the player looks at.
 */
class LocalOpenings(
    private val prep_: () -> PrepStore,
    private val games_: () -> GamesStore,
    private val searches: Searches,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val book_: () -> Book = { Book.bundled },
    private val now: () -> Long = System::currentTimeMillis,
) : OpeningPrep {
    private val store get() = prep_()
    private val book get() = book_()
    private val starters by lazy { Starters.of(book) }

    private val _studies = MutableStateFlow<List<PrepStudy>>(emptyList())
    override val studies: StateFlow<List<PrepStudy>> = _studies.asStateFlow()
    private val _weakSpots = MutableStateFlow<List<PrepMemory>>(emptyList())
    override val weakSpots: StateFlow<List<PrepMemory>> = _weakSpots.asStateFlow()

    private var library: PrepLibrary? = null
    private val libraryLock = Any()
    private val listLock = Any()
    private val weakLock = Any()
    /** Counts chapter changes; the weak spots follow behind, so a save never waits for them. */
    private val chapterChanges = MutableStateFlow(0)
    /** When a save added a move, by chapter and path. A played move is saved before it is recorded, and must not count as prepared by that. */
    private val justAdded = ConcurrentHashMap<Pair<String, List<String>>, Long>()
    private val exploring = Mutex()
    private val scanning = Mutex()

    init {
        scope.launch(io) {
            combine(_studies.subscriptionCount, _weakSpots.subscriptionCount, Int::plus).first { it > 0 }
            refreshStudies()
            chapterChanges.collect { refreshWeakSpots() }
        }
    }

    private suspend fun <T> work(block: suspend () -> T): T = withContext(io) { block() }

    // ---- Lists ----

    private fun library(): PrepLibrary = synchronized(libraryLock) { library ?: PrepLibrary(store.chapters()).also { library = it } }

    private fun refreshStudies() = synchronized(listLock) {
        val chapters = library().chapters.groupBy { it.studyId }
        _studies.value = store.studies().map { s ->
            PrepStudy(s.id, s.title, chapters[s.id].orEmpty().map { PrepChapterInfo(it.id, it.title, it.repertoire?.side(), it.arrivals.size) })
        }
    }

    private fun chaptersChanged() {
        synchronized(libraryLock) { library = null }
        refreshStudies()
        chapterChanges.update { it + 1 }
    }

    private fun refreshWeakSpots() = synchronized(weakLock) {
        val library = library()
        val repertoire = library.repertoire
        _weakSpots.value = store.remembered().filter { p -> p.mistakes > 0 || repertoire.own(null, p.key).isNotEmpty() }.mapNotNull { p ->
            val seen = store.observations(p.key)
            val off = seen.filterTo(HashSet()) { it.deviates(repertoire) }
            Memories.summarize(seen) { it in off || PrepFlags.MISTAKE in it.flags }.takeIf { it.errors > 0 }?.let { Triple(p.key, it, off.isNotEmpty()) }
        }.sortedWith(compareBy({ -it.second.errors }, { -it.second.seen }, { -it.second.lastSeen })).take(WEAK_SPOTS)
            .map { (key, memory, off) -> memory.core(book, repertoire, off, library.find(key, memory.last)) }
    }

    // ---- Book ----

    override suspend fun starters(): List<OpeningStarter> = work {
        starters.map { OpeningStarter(it.label, it.side.side(), it.uci, it.sans, Explorer.positionAt(Position.start().fen(), it.uci).fen()) }
    }

    /** The study picked openings go to, made when the first one is picked. */
    private fun studyFor(side: Side?): String = Starters.studyId(side?.color()).also { id ->
        if (store.studies().none { it.id == id }) store.createStudy(if (side == null) "Openings" else "${side.label} openings", id)
    }

    override suspend fun openStarter(label: String): OpenedChapter = work {
        val starter = requireNotNull(starters.firstOrNull { it.label == label }) { "There is no opening called $label" }
        store.transaction {
            studyFor(starter.side.side())
            val chapter = store.chapter(starter.chapter.id)
            // An existing chapter keeps every edit; the card's moves are only added when they are missing.
            if (chapter == null) store.add(starter.chapter)
            else if (chapter.initialFen == starter.chapter.initialFen && PrepTrees.nodeAt(chapter.children, starter.uci) == null) {
                store.save(chapter.copy(children = PrepTrees.add(chapter.children, chapter.initialFen, starter.uci)))
            }
        }
        chaptersChanged()
        OpenedChapter(starter.chapter.id, starter.uci)
    }

    override suspend fun search(query: String, limit: Int): List<OpeningLine> = work { book.search(query, limit).map { OpeningLine(it.id, it.eco, it.name, it.uci, it.sans) } }

    override suspend fun addOpening(openingId: String, side: Side?, studyId: String?): OpenedChapter = work {
        val line = requireNotNull(book.line(openingId)) { "That opening is not in the book" }
        val chapter = store.transaction {
            val study = studyId ?: studyFor(side)
            // Picking the same line again opens the chapter it made.
            store.chapters().firstOrNull { it.studyId == study && it.title == line.name && it.repertoire?.side() == side && PrepTrees.nodeAt(it.children, line.uci) != null }
                ?: store.add(Starters.chapter("", study, line.name, listOf(line), side?.color()))
        }
        chaptersChanged()
        OpenedChapter(chapter.id, line.uci)
    }

    override suspend fun theory(fen: String): TheoryView = work {
        val at = book.at(PrepFen.normalized(fen))
        TheoryView(at != null, at?.names.orEmpty(), at?.moves.orEmpty().map { TheoryMove(it.uci, it.san, it.names.take(NAMES)) })
    }

    // ---- Studies and chapters ----

    private fun titled(title: String) = PrepTrees.title(title).also { require(it.isNotEmpty()) { "Give it a name first" } }

    override suspend fun createStudy(title: String): String = work { store.createStudy(titled(title)).also { chaptersChanged() } }
    override suspend fun renameStudy(studyId: String, title: String) = work { store.renameStudy(studyId, titled(title)); chaptersChanged() }
    override suspend fun deleteStudy(studyId: String) = work { store.deleteStudy(studyId); chaptersChanged() }
    override suspend fun deleteChapter(chapterId: String) = work { store.deleteChapter(chapterId); chaptersChanged() }

    override suspend fun createChapter(studyId: String, title: String, side: Side?, initialFen: String): String = work {
        val fen = try { Position.fromFen(initialFen).fen() } catch (e: LunaError) { throw IllegalArgumentException(e.message, e) }
        store.add(Chapter("", studyId, titled(title), side?.color(), fen)).id.also { chaptersChanged() }
    }

    override suspend fun importPgn(studyId: String, pgn: String, side: Side?): List<String> = work {
        val chapters = PrepTrees.importPgn(pgn, studyId, side?.color())
        store.transaction { chapters.map { store.add(it).id } }.also { chaptersChanged() }
    }

    override suspend fun exportPgn(chapterId: String): String = work {
        val chapter = stored(chapterId)
        PrepTrees.toPgn(chapter, store.studies().first { it.id == chapter.studyId }.title)
    }

    private fun stored(chapterId: String): Chapter = requireNotNull(store.chapter(chapterId)) { "That chapter is no longer on this phone" }

    override suspend fun chapter(chapterId: String): PrepChapter? = work { store.chapter(chapterId)?.core() }

    override suspend fun save(chapter: PrepChapter): PrepChapter = work {
        var added = emptySet<List<String>>()
        val saved = store.transaction {
            val old = stored(chapter.id)
            if (old.revision != chapter.revision) throw PrepConflictException()
            val next = old.edited(chapter)
            if (next == old) old else store.save(next).also { s -> added = s.arrivals.mapTo(HashSet()) { it.path } - old.arrivals.mapTo(HashSet()) { it.path } }
        }
        justAdded.values.removeAll { now() - it > JUST_ADDED_MS }
        for (path in added) justAdded[chapter.id to path] = now()
        if (saved.revision != chapter.revision) chaptersChanged()
        // The caller's tree, so the moves it has selected keep their ids.
        chapter.copy(title = saved.title, revision = saved.revision)
    }

    // ---- Memory ----

    /** The move with Stockfish's verdict, or null when it cannot be had now. */
    private suspend fun judged(o: Observation): Observation? = try {
        withTimeoutOrNull(JUDGE_MS) {
            val before = searches.review(o.fen, JUDGE_DEPTH, JUDGE_LINES)
            Memories.assess(o, before, searches.review(Position.fromStrictFen(o.fen).play(o.move).fen(), JUDGE_DEPTH, JUDGE_LINES))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation = work {
        val chapter = stored(chapterId)
        val id = UUID.randomUUID().toString()
        val played = chapterId to path + uci
        val isNew = justAdded[played]?.let { now() - it <= JUST_ADDED_MS } == true
        val repertoire = if (!isNew) library().repertoire
            else Repertoire(library().chapters.map { if (it.id == chapterId) it.copy(children = it.children.without(played.second)) else it })
        // Remembered before the search, so leaving the screen never loses the move.
        val pending = store.record(Memories.observe(id, chapterId, Explorer.positionAt(chapter.initialFen, path).fen(), uci, chapter.repertoire, book,
            repertoire, Observation.PRACTICE, id, now()).practised(repertoire))
        val done = judged(pending)?.let(store::record) ?: pending
        // Playing it again is following the chapter; asking again after a failed search is not.
        if (done.classification != null) justAdded.remove(played)
        refreshWeakSpots()
        done.core(book, repertoire)
    }

    /** When a game was played, as far as its headers say. */
    private fun playedAt(game: Game): Long {
        val date = game.summary.playedAt?.split('.')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 3 }
        val time = game.headers["UTCTime"]?.split(':')?.mapNotNull(String::toIntOrNull)?.takeIf { it.size == 3 } ?: listOf(12, 0, 0)
        return date?.let { (y, m, d) -> runCatching { LocalDateTime.of(y, m, d, time[0], time[1], time[2]).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull() }
            ?.coerceAtMost(now()) ?: now()
    }

    override suspend fun scanGames(): PrepScan = work {
        scanning.withLock {
            val library = library()
            val repertoire = library.repertoire
            val games = store.games()
            val scanned = store.scannedGames()
            val fresh = ArrayList<Observation>()
            for ((id, side) in games) {
                if (side == null || id in scanned) continue
                val game = games_().get(id) ?: continue
                val owner = library.chapters.firstOrNull { it.repertoire == side.color() }?.id
                val at = playedAt(game)
                fresh += store.transaction {
                    game.plies.take(SCAN_PLIES).map { ply ->
                        store.record(Memories.observe(UUID.randomUUID().toString(), owner, ply.fenBefore, ply.uci, side.color(), book, repertoire, Observation.GAME, "$id:${ply.ply}", at))
                    }
                }
            }
            for (id in store.gamesToJudge()) judgeFromReviews(id)
            if (fresh.isNotEmpty()) refreshWeakSpots()

            // Stockfish only judges a few moves itself: where the newest games left the player's preparation, and practice it missed.
            val doubtful = fresh.filter { o -> o.turn == o.side && (o.deviates(repertoire) || PrepFlags.LEFT_THEORY in o.flags) && store.find(o.source, o.sourceId)?.classification == null }
                .distinctBy { it.sourceId.substringBefore(':') }
            for (o in (store.unjudged(Observation.PRACTICE, SCAN_SEARCHES) + doubtful).take(SCAN_SEARCHES)) store.record(judged(o) ?: break)
            refreshWeakSpots()

            val differences = fresh.count { o ->
                o.deviates(repertoire) || (store.find(o.source, o.sourceId) ?: o).flags.any { it != PrepFlags.DEVIATION }
            }
            PrepScan(games.count { it.side != null }, differences, games.count { it.side == null })
        }
    }

    /** Uses the searches a review of the game already made. */
    private fun judgeFromReviews(gameId: String) = store.transaction {
        val plies = store.reviewedPlies(gameId, SCAN_PLIES).map { Json.parse(it).asObject() }
        for (ply in plies) {
            val o = store.find(Observation.GAME, "$gameId:${ply.number("ply").toInt()}") ?: continue
            if (o.classification != null || o.move != ply["uci"] || o.key != PrepFen.key(ply["fenBefore"] as String)) continue
            store.record(Memories.assess(o, AnalysisJson.decode(ply["analysis"]), AnalysisJson.decode(ply["afterAnalysis"])))
        }
    }

    // ---- Lines beyond the chapter ----

    private fun explorations(chapterId: String): List<Exploration> =
        store.explorations(chapterId).mapNotNull { json -> runCatching { ExplorationJson.decode(json) }.getOrNull() }

    private fun explored(chapter: Chapter): List<Explored> = explorations(chapter.id).filter { it.initialFen == chapter.initialFen }.flatMap { it.results }

    private fun PrepBranch.core() = PrepVariation(
        when (source) { Variations.STUDY -> PrepSource.STUDY; Variations.ENGINE -> PrepSource.ENGINE; else -> PrepSource.BOOK }, uci, sans, namedAs, summary, score?.core(),
    )

    override suspend fun variations(chapterId: String, path: List<String>): List<VariationGroup> = work {
        val chapter = stored(chapterId)
        Variations.groups(chapter, path, book, explored(chapter)).map { g -> VariationGroup(g.path, g.after, g.branches.map { it.core() }) }
    }

    override suspend fun sharedPositions(chapterId: String, path: List<String>): List<SharedPosition> = work {
        val chapter = stored(chapterId)
        val onThisLine = Transpositions.queries(chapter, path, explored(chapter)).filter { it.path.size >= path.size && it.path.subList(0, path.size) == path }
        Transpositions.find(book, chapter, library().positions, onThisLine).map { h ->
            SharedPosition(h.fen, h.name, h.sans, h.covered?.let { OpenedChapter(it.chapter.id, it.path) }, h.newMoves.map { TheoryMove(it.uci, it.san, it.names) })
        }
    }

    override fun explore(chapterId: String, path: List<String>, options: PrepExploreOptions): Flow<PrepExploreEvent> = flow {
        exploring.withLock {
            val chapter = stored(chapterId)
            val bounds = ExploreOptions(
                depth = options.depth.coerceIn(8, 30), multipv = options.multiPv.coerceIn(2, 5), movetime = 0, maxPositions = options.maxPositions.coerceIn(1, 32), totalMs = EXPLORE_MS,
            )
            var state = explorations(chapterId).firstOrNull { it.status != Exploration.COMPLETE && it.initialFen == chapter.initialFen && it.options == bounds && it.start == path }
                ?: Explorer.start(UUID.randomUUID().toString(), chapter, path, bounds)
            val repertoire = library().repertoire
            val began = System.nanoTime()
            fun elapsed() = (System.nanoTime() - began) / 1e6
            fun keep(status: String, ms: Double = 0.0) { state = state.copy(status = status, elapsedMs = state.elapsedMs + ms); store.saveExploration(state.id, chapterId, ExplorationJson.encode(state)) }
            var status = Exploration.PAUSED
            keep(Exploration.RUNNING)
            try {
                while (true) {
                    state = Explorer.skipSeen(state)
                    val item = state.next
                    emit(PrepExploreEvent.Progress(state.results.size, if (item == null) state.results.size else bounds.maxPositions, bounds.depth))
                    if (item == null) { status = Exploration.COMPLETE; break }
                    val fen = Explorer.positionAt(state.initialFen, item.path).fen()
                    val analysis = withTimeoutOrNull((EXPLORE_MS - elapsed()).toLong()) { searches.review(fen, bounds.depth, bounds.multipv) } ?: break
                    val next = Explorer.finish(state, chapter, analysis, book, repertoire)
                    val found = next.results.last()
                    // The position and the new state are kept together, on top of whatever the player changed meanwhile.
                    val saved = store.transaction {
                        val latest = stored(chapterId)
                        check(latest.initialFen == chapter.initialFen) { "This chapter starts from another position now. Explore it again." }
                        store.saveExploration(next.id, chapterId, ExplorationJson.encode(next))
                        val grafted = Explorer.graft(latest, found, bounds, item.ply)
                        if (grafted == latest) latest else store.save(grafted)
                    }
                    state = next
                    chaptersChanged()
                    emit(PrepExploreEvent.Found(found.path, found.insights.filter { it.kind != PrepInsight.PLAN }.map { it.text }, saved.core()))
                }
            } finally {
                if (store.chapter(chapterId) != null) keep(status, elapsed())
            }
        }
    }.flowOn(io)

    private companion object {
        const val WEAK_SPOTS = 100
        const val JUST_ADDED_MS = 5 * 60_000L
        const val NAMES = 5
        /** The desktop's scan depth into a game. */
        const val SCAN_PLIES = 30
        const val SCAN_SEARCHES = 4
        /** The depth and lines exploring uses by default, so a position explored once is judged at once. */
        const val JUDGE_DEPTH = 16
        const val JUDGE_LINES = 3
        const val JUDGE_MS = 60_000L
        /** The desktop's longest exploration; starting it again goes on from there. */
        const val EXPLORE_MS = 120_000
    }
}
