package app.luna.chess

import android.app.Application
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.prep.Observation
import app.luna.chess.core.OpenedChapter
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepConflictException
import app.luna.chess.core.PrepExploreEvent
import app.luna.chess.core.PrepExploreOptions
import app.luna.chess.core.PrepFlag
import app.luna.chess.core.PrepSource
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.fake.FakeSettingsStore
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.data.LunaData
import app.luna.chess.data.db.queryRow
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json
import app.luna.chess.data.store.ChapterJson
import app.luna.chess.data.store.ObservationJson
import app.luna.chess.data.store.SqlitePrepStore
import app.luna.chess.engine.analysis.AnalysisCache
import app.luna.chess.engine.analysis.Analyzer
import app.luna.chess.engine.uci.EnginePool
import app.luna.chess.engine.uci.FakeUciTransport
import app.luna.chess.engine.uci.UciOptions
import app.luna.chess.engine.uci.UciProcess
import app.luna.chess.services.EngineSearches
import app.luna.chess.services.ExplorationJson
import app.luna.chess.services.LocalOpenings
import app.luna.chess.services.LocalReviews
import app.luna.chess.services.OnlineGames
import app.luna.chess.services.Searches
import app.luna.chess.services.StoredEngineCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Collections

/** The opening studio over real SQLite, with scripted searches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OpeningsServiceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var data: LunaData
    private val engine = Script()

    /** Three legal moves a position. White wins 50 points everywhere except after a move in [bad], where the mover loses 40. */
    private class Script : Searches {
        val searched: MutableList<String> = Collections.synchronizedList(ArrayList())
        val bad = HashMap<String, Double>()
        var broken = false
        var before: suspend (String) -> Unit = {}
        override suspend fun review(fen: String, depth: Int, multipv: Int): AnalysisResult {
            before(fen)
            if (broken) throw LunaError("engine_unavailable", "no engine")
            searched += fen
            val win = bad[fen] ?: 50.0
            val score = Score(((win - 50) * 10).toInt(), null, win)
            val lines = Position.fromStrictFen(fen).legalMoves().take(multipv).mapIndexed { i, m -> Line(i + 1, m, score, depth, listOf(m.uci), listOf(m.san)) }
            return AnalysisResult(fen, depth, multipv, "Script", null, null, score, lines)
        }
        override suspend fun analyze(fen: String, depth: Int, multipv: Int) = error("not used")
        override suspend fun threatBefore(fen: String, analysis: AnalysisResult) = error("not used")
        override suspend fun evidence(fen: String, depth: Int, multipv: Int) = error("not used")
    }

    @Before fun open() {
        RuntimeEnvironment.getApplication().deleteDatabase(DB)
        data = LunaData(RuntimeEnvironment.getApplication(), DB)
    }
    @After fun close() { scope.cancel(); data.close() }

    private fun prep(searches: Searches = engine) = LocalOpenings({ SqlitePrepStore(data.database.writableDatabase) }, { data.games }, searches, scope, Dispatchers.IO)
    private fun reviews(searches: Searches) =
        LocalReviews({ data.games }, { data.reviews }, searches, OnlineGames(Dispatchers.IO) { _, _ -> error("no network in tests") }, FakeSettingsStore(), scope, Dispatchers.IO)
    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }
    private fun fixture(part: String) = (Json.parse(javaClass.getResource("/prep-studio.json")!!.readText()) as Map<*, *>)[part]
    private fun storedJson(id: String) = data.database.writableDatabase.queryRow("SELECT chapter_json FROM prep_chapters WHERE id=?", arrayOf(id)) { it.string("chapter_json") }!!
    private fun PrepChapter.at(vararg uci: String) = tree.node(uci.fold(MoveTree.ROOT) { id, u -> tree.node(id).children.first { tree.node(it).uci == u } })
    private fun plain(v: Any?): Any? = when (v) {
        is Number -> v.toDouble(); is Map<*, *> -> v.mapValues { plain(it.value) }; is List<*> -> v.map(::plain); else -> v
    }
    private suspend fun chapter(p: LocalOpenings, pgn: String, side: Side? = Side.WHITE) = p.importPgn(p.createStudy("Mine"), pgn, side).single()

    @Test fun rowsAreTheDesktops() {
        for ((part, again) in listOf<Pair<String, (String) -> String>>(
            "chapter" to { ChapterJson.encode(ChapterJson.decode(it)) }, "observation" to { ObservationJson.encode(ObservationJson.decode(it, "fixture-chapter")) },
            "exploration" to { ExplorationJson.encode(ExplorationJson.decode(it)) },
        )) assertEquals(plain(fixture(part)), plain(Json.parse(again(Json.write(fixture(part))))))
    }

    @Test fun aPhoneSaveKeepsWhatThePhoneDoesNotShow() = test {
        val p = prep()
        val study = p.createStudy("Desktop")
        val raw = """{"studyId":"$study","title":"T","repertoire":"w","initialFen":"${MoveTree.START_FEN}","headers":{"Event":"X"},"rootComment":"Root","rootShapes":[{"from":"e4","to":"e4","brush":"red"}],
            "children":[{"id":"e2e4","uci":"e2e4","san":"e4","fen":"rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1","prepStatus":"repertoire","shapes":[{"from":"e2","to":"e4","brush":"green"}],
            "comment":"Old","nags":[1,14],"future":{"a":[1]},"children":[]}],"id":"c","revision":3,"tags":["sharp"]}"""
        data.database.writableDatabase.write("INSERT INTO prep_chapters VALUES (?,?,?,?,?,?)", "c", study, "T", 0, 3, raw)
        val chapter = p.chapter("c")!!
        assertEquals("Root", chapter.tree.node(MoveTree.ROOT).comment); assertEquals(setOf(Nag.GOOD), chapter.at("e2e4").nags)
        val e4 = chapter.at("e2e4").id
        val grown = chapter.tree.withComment(e4, "New")
        val saved = p.save(chapter.copy(tree = grown))
        assertEquals(4, saved.revision); assertEquals("ids stay good", "New", saved.tree.node(e4).comment)
        @Suppress("UNCHECKED_CAST") val json = Json.parse(storedJson("c")) as Map<String, Any?>
        val before = Json.parse(raw) as Map<*, *>
        val node = (before["children"] as List<*>)[0] as Map<*, *>
        assertEquals(plain(before + ("revision" to 4) + ("children" to listOf(node + ("comment" to "New")))), plain(json))
        assertEquals("nothing changed, nothing is written", 4, p.save(p.chapter("c")!!).revision)
        assertThrows(PrepConflictException::class.java) { runBlocking { p.save(chapter) } }
        assertEquals("New", p.chapter("c")!!.at("e2e4").comment)
    }

    @Test fun studiesListThemselvesAndSurviveARestart() = test {
        val p = prep()
        assertTrue(p.studies.value.isEmpty())
        val study = p.createStudy("  My   lines ")
        val id = p.createChapter(study, "Endgame", Side.BLACK, "4k3/8/8/8/8/8/4P3/4K3 b - - 3 40")
        p.renameStudy(study, "Lines")
        val row = p.studies.value.single()
        assertEquals("Lines", row.title); assertEquals(listOf(id), row.chapters.map { it.id }); assertEquals(0, row.chapters[0].moves)
        assertEquals("4k3/8/8/8/8/8/4P3/4K3 b - - 3 40", p.chapter(id)!!.tree.rootFen)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { p.createStudy("  ") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { p.createChapter(study, "x", null, "nonsense") } }
        assertEquals("a new process reads the same", listOf(row), prep().studies.first { it.isNotEmpty() })
        p.deleteStudy(study)
        assertTrue(p.studies.value.isEmpty()); assertNull(p.chapter(id))
    }

    @Test fun pgnComesInAndGoesOutWhole() = test {
        val p = prep()
        val study = p.createStudy("Mine")
        val pgn = "[Event \"A\"]\n\n{ Plan } 1. e4 $1 { Centre } e5 (1... c5 { Sicilian }) 2. Nf3 *\n\n[Event \"B\"]\n\n1. d4 *"
        val ids = p.importPgn(study, pgn, Side.WHITE)
        assertEquals(listOf("A", "B"), p.studies.value.single().chapters.map { it.title }); assertEquals(4, p.studies.value.single().chapters[0].moves)
        val again = p.chapter(p.importPgn(study, p.exportPgn(ids[0]), null).single())!!
        assertEquals(p.chapter(ids[0])!!.tree, again.tree); assertEquals(Side.WHITE, again.side); assertEquals("Sicilian", again.at("e2e4", "c7c5").comment)
        assertThrows(LunaError::class.java) { runBlocking { p.importPgn(study, "1. e4 *\n\n1. e5 *", null) } }
        assertEquals("a bad file adds nothing", 3, p.studies.value.single().chapters.size)
    }

    @Test fun startersOpenOnceAndKeepEdits() = test {
        val p = prep()
        val starter = p.starters().first { it.side == Side.BLACK }
        assertEquals(starter.fen, starter.uci.fold(Position.start()) { at, uci -> at.play(uci) }.fen())
        val opened = p.openStarter(starter.label)
        assertEquals(starter.uci, opened.path)
        val chapter = p.chapter(opened.chapterId)!!
        val edited = p.save(chapter.copy(title = "Renamed", tree = chapter.tree.withComment(chapter.at(starter.uci[0]).id, "Mine")))
        assertEquals(opened, p.openStarter(starter.label))
        assertEquals("Mine", p.chapter(opened.chapterId)!!.at(starter.uci[0]).comment); assertEquals(edited.revision, p.chapter(opened.chapterId)!!.revision)
        assertEquals(listOf("Black openings"), p.studies.value.map { it.title })
        p.save(edited.copy(tree = MoveTree.start()))
        p.openStarter(starter.label)
        assertEquals("missing card moves come back", starter.uci.last(), p.chapter(opened.chapterId)!!.at(*starter.uci.toTypedArray()).uci)

        val line = p.search("najdorf", 1).single()
        val added = p.addOpening(line.id, Side.WHITE)
        assertEquals(line.uci, added.path); assertEquals("the same line is not added twice", added, p.addOpening(line.id, Side.WHITE))
        assertTrue(p.search("").isEmpty()); assertTrue(p.theory(MoveTree.START_FEN).known); assertFalse(p.theory("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1").known)
    }

    @Test fun aPractisedMoveIsJudgedAndRemembered() = test {
        val p = prep()
        val id = chapter(p, "1. e4 e5 2. Nf3 *")
        val after = Position.start().play("g2g4").fen()
        engine.bad[after] = 10.0
        val seen = p.record(id, emptyList(), "g2g4")
        assertEquals("g4", seen.san); assertEquals(Classification.BLUNDER, seen.classification); assertEquals(40.0, seen.loss!!, 1e-9)
        assertEquals(setOf(PrepFlag.REPERTOIRE_DEVIATION, PrepFlag.ENGINE_MISTAKE), seen.flags); assertEquals(listOf("e4"), seen.preparedMoves); assertTrue("d4" in seen.bookMoves)
        assertEquals("the chapter is as it was", 1, p.chapter(id)!!.tree.node(MoveTree.ROOT).children.size)
        val weak = p.weakSpots.value.single()
        assertEquals(1, weak.errors); assertEquals(OpenedChapter(id, emptyList()), weak.at)
        assertTrue("a good move is no weak spot", p.record(id, emptyList(), "e2e4").flags.isEmpty())
        assertEquals(2, p.weakSpots.value.single().seen)
        assertEquals(p.weakSpots.value, prep().weakSpots.first { it.isNotEmpty() })
        p.deleteChapter(id)
        assertNull("the memory outlives its chapter", p.weakSpots.first { it.single().at == null }.single().at)
    }

    @Test fun aPlayedMoveIsJudgedAgainstTheChapterBeforeIt() = test {
        val p = prep()
        val id = chapter(p, "1. e4 *")
        suspend fun play(before: List<String>, uci: String) {
            val c = p.chapter(id)!!
            val at = before.fold(MoveTree.ROOT) { n, u -> c.tree.child(n, u)!! }
            val move = Position.fromStrictFen(c.tree.fenAt(at)).legalMoves().first { it.uci == uci }
            p.save(c.copy(tree = c.tree.add(at, uci, move.san, Position.fromStrictFen(c.tree.fenAt(at)).play(uci).fen()).first))
        }
        play(emptyList(), "d2d4")
        play(listOf("d2d4"), "d7d5") // the game went on before the first move was judged
        engine.broken = true
        assertEquals(setOf(PrepFlag.REPERTOIRE_DEVIATION), p.record(id, emptyList(), "d2d4").flags)
        engine.broken = false
        val seen = p.record(id, emptyList(), "d2d4")
        assertEquals("asking again gives the same answer", setOf(PrepFlag.REPERTOIRE_DEVIATION), seen.flags); assertEquals(listOf("e4"), seen.preparedMoves)
        assertEquals(2, p.weakSpots.value.single().errors); assertEquals(p.weakSpots.value, prep().weakSpots.first { it.isNotEmpty() })
        val again = p.record(id, emptyList(), "d2d4")
        assertTrue("now it is in the chapter", again.flags.isEmpty()); assertEquals(setOf("e4", "d4"), again.preparedMoves.toSet())
        play(listOf("d2d4", "d7d5"), "c2c4")
        assertTrue("nothing was prepared here", p.record(id, listOf("d2d4", "d7d5"), "c2c4").flags.isEmpty())
    }

    @Test fun withoutAnEngineTheMoveIsKeptUnjudgedAndJudgedLater() = test {
        val p = prep()
        val id = chapter(p, "1. e4 *")
        engine.broken = true
        val seen = p.record(id, listOf("e2e4"), "e7e5")
        assertNull(seen.classification); assertNull(seen.loss); assertNull(seen.score); assertNull(seen.bestSan)
        engine.broken = false
        p.scanGames()
        val store = SqlitePrepStore(data.database.writableDatabase)
        assertTrue(store.unjudged(Observation.PRACTICE, 10).isEmpty()); assertEquals(2, engine.searched.size)
    }

    @Test fun gamesAreScannedOnceAndCheaply() = test {
        val p = prep()
        val r = reviews(engine)
        chapter(p, "1. e4 e5 2. Nf3 *")
        r.importPgn("[White \"A\"]\n\n1. e4 e5 2. Ke2 Nc6 *", Side.WHITE)
        r.importPgn("[White \"B\"]\n\n1. d4 d5 *", null)
        val wrong = "e2e4 e7e5 e1e2".split(' ').fold(Position.start()) { at, uci -> at.play(uci) }.fen()
        engine.bad[wrong] = 10.0
        val scan = p.scanGames()
        assertEquals(1, scan.games); assertEquals(1, scan.skippedUnknownSide); assertTrue(scan.remembered >= 1)
        val weak = p.weakSpots.value.single()
        assertEquals("Ke2", weak.last.san); assertEquals(Classification.BLUNDER, weak.last.classification)
        assertTrue(weak.flags.containsAll(setOf(PrepFlag.REPERTOIRE_DEVIATION, PrepFlag.ENGINE_MISTAKE)))
        assertEquals("one move is searched", 2, engine.searched.size)
        val again = p.scanGames()
        assertEquals(0, again.remembered); assertEquals(2, engine.searched.size); assertEquals(listOf(weak), p.weakSpots.value)
    }

    @Test fun reviewsJudgeScannedMovesWithoutSearching() = test {
        val pool = EnginePool(listOf(UciProcess({ FakeUciTransport("evidence", ArrayList()) }, UciOptions(hashMb = 32)))).also { it.start() }
        val r = reviews(EngineSearches({ Analyzer(pool, AnalysisCache(StoredEngineCache(data.analysisCache))) }, Dispatchers.IO))
        val p = prep()
        val game = r.importPgn("1. e4 e5 2. Nf3 Nc6 *", Side.WHITE).single()
        p.scanGames()
        assertEquals(emptyList<String>(), engine.searched)
        r.review(r.startReview(game.id, ReviewOptions(12, 3))).last()
        p.scanGames()
        assertEquals(emptyList<String>(), engine.searched)
        val store = SqlitePrepStore(data.database.writableDatabase)
        val plies = data.reviews.get(data.reviews.latestForGame(game.id)!!)!!.plies
        for (ply in plies) assertEquals(ply.classification, store.find(Observation.GAME, "${game.id}:${ply.ply}")!!.classification)
        assertTrue(store.gamesToJudge().isEmpty())
    }

    @Test fun exploringStoresEachPositionAndGoesOnAfterCancelling() = test {
        val p = prep()
        val id = chapter(p, "1. e4 { Mine } *")
        val options = PrepExploreOptions(maxPositions = 3)
        engine.before = { if (engine.searched.size == 1) awaitCancellation() }
        val first = p.explore(id, listOf("e2e4"), options).take(2).toList()
        assertEquals(PrepExploreEvent.Progress(0, 3, 16), first[0])
        val found = first[1] as PrepExploreEvent.Found
        assertEquals(listOf("e2e4"), found.path); assertEquals(found.chapter, p.chapter(id)); assertEquals("Mine", found.chapter.at("e2e4").comment)
        assertEquals(2, found.chapter.at("e2e4").children.size)

        // An edit made while the search runs is kept.
        engine.before = { engine.before = {}; val c = p.chapter(id)!!; p.save(c.copy(tree = c.tree.withComment(c.at("e2e4").id, "Edited"))) }
        val rest = prep().explore(id, listOf("e2e4"), options).toList()
        assertEquals("the first position is not searched again", 1, (rest.first() as PrepExploreEvent.Progress).done)
        assertEquals(PrepExploreEvent.Progress(3, 3, 16), rest.last())
        assertEquals(3, engine.searched.distinct().size); assertEquals(3, engine.searched.size)
        assertEquals("Edited", p.chapter(id)!!.at("e2e4").comment)
        val groups = p.variations(id, listOf("e2e4"))
        assertEquals("after 1.e4", groups.first().after); assertTrue(groups.first().variations.any { it.source == PrepSource.BOOK })
    }

    @Test fun exploringWithoutAnEngineSaysSoAndCanGoOn() = test {
        val p = prep()
        val id = chapter(p, "1. e4 *")
        engine.broken = true
        assertThrows(LunaError::class.java) { runBlocking { p.explore(id, emptyList()).toList() } }
        engine.broken = false
        assertTrue(p.explore(id, emptyList(), PrepExploreOptions(maxPositions = 1)).toList().any { it is PrepExploreEvent.Found })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { p.explore("gone", emptyList()).toList() } }
    }

    @Test fun otherMoveOrdersPointToTheirChapter() = test {
        val p = prep()
        val mine = chapter(p, "1. d4 Nf6 2. c4 e6 *")
        val other = chapter(p, "[Event \"English\"]\n\n1. c4 Nf6 2. d4 e6 3. Nc3 *")
        val path = listOf("d2d4", "g8f6", "c2c4", "e7e6")
        val hit = p.sharedPositions(mine, path).first { it.open?.chapterId == other }
        assertEquals(listOf("c2c4", "g8f6", "d2d4", "e7e6"), hit.open!!.path); assertTrue(hit.newMoves.any { it.san == "Nc3" })
        assertNotNull(p.chapter(other))
    }

    private companion object { const val DB = "openings.db" }
}
