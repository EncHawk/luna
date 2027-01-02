package app.luna.chess.coach.prep

import app.luna.chess.coach.Constants.START_FEN
import app.luna.chess.coach.LunaError
import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Color
import app.luna.chess.coach.chess.Position
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The desktop's own expectations (tests/unit/prep-*.test.ts) for chapters, memory and exploring. */
class PrepLogicTest {
    private val book = Book.parse("eco\tname\tpgn\nC20\tKing Pawn\t1. e4 e5\n")
    private val noBook = Book.parse("eco\tname\tpgn\n")
    private val none = Repertoire(emptyList())
    private val pgn = "[Event \"Chapter A\"]\n\n{ Root plan [%csl Re4] } 1. e4 $5 { Centre [%cal Ge2e4] } e5 (1... c5 $1 { Sicilian [%csl Yd5] }) 2. Nf3 *"

    private fun import(text: String, side: Color? = null) = PrepTrees.importPgn(text, "study", side)
    private fun result(fen: String, white: Double, best: String? = null): AnalysisResult {
        val moves = Position.fromStrictFen(fen).legalMoves()
        val move = moves.firstOrNull { it.uci == best } ?: moves.first()
        val score = Score(if (white > 50) 100 else -200, null, white)
        return AnalysisResult(fen, 10, 3, "Fixture", null, null, score, listOf(Line(1, move, score, 10, listOf(move.uci), listOf(move.san))))
    }
    /** Three lines: the first is 50 points better for White than the others. */
    private fun lines(fen: String): AnalysisResult {
        val lines = Position.fromStrictFen(fen).legalMoves().take(3).mapIndexed { i, m ->
            Line(i + 1, m, Score(if (i == 0) 100 else -100, null, if (i == 0) 75.0 else 25.0), 10, listOf(m.uci), listOf(m.san))
        }
        return AnalysisResult(fen, 10, 3, "Fixture", null, null, lines.firstOrNull()?.score ?: Score(0, null, 50.0), lines)
    }

    // ---- Chapters ----

    @Test fun pgnKeepsCommentsDrawingsNagsVariationsAndSide() {
        val chapter = import(pgn, Color.WHITE).single()
        assertEquals("Chapter A", chapter.title)
        assertEquals("Root plan", chapter.rootComment); assertEquals(listOf(PrepShape("e4", "e4", "red")), chapter.rootShapes)
        val e4 = chapter.children.single()
        assertEquals(listOf(PrepShape("e2", "e4", "green")), e4.shapes); assertEquals("Centre", e4.comment); assertEquals(listOf(5), e4.nags)
        assertEquals(listOf("e5", "c5"), e4.children.map { it.san })
        val marked = chapter.copy(children = PrepTrees.add(chapter.children, chapter.initialFen, listOf("d2d4", "d7d5"), PrepStatus.TRANSPOSITION))
        val exported = PrepTrees.toPgn(marked, "My \"study\"")
        val again = import(exported + "\n" + exported)
        assertEquals(2, again.size)
        assertEquals(marked.children, again[0].children); assertEquals(chapter.rootShapes, again[0].rootShapes); assertEquals("Root plan", again[0].rootComment)
        assertEquals(Color.WHITE, again[0].repertoire); assertEquals("Chapter A", again[0].title)
        assertEquals("tags never leak into comments", null, again[0].children[1].comment)
    }

    @Test fun pgnFromAPositionEmptyChaptersAndErrors() {
        val fen = "4k3/8/8/8/8/8/4P3/4K3 b - - 3 40"
        val chapter = Chapter("c", "s", "Endgame", null, fen, PrepTrees.add(emptyList(), fen, listOf("e8d7", "e2e4")))
        assertTrue(PrepTrees.toPgn(chapter, "S").contains("40... Kd7 41. e4"))
        assertEquals(chapter.children, import(PrepTrees.toPgn(chapter, "S")).single().children)
        assertEquals(fen, import(PrepTrees.toPgn(chapter.copy(children = emptyList()), "S")).single().initialFen)
        for ((text, message) in listOf("" to "No moves", "1. e4 Ke4 *" to "Ke4 is not legal at move 1", "[Variant \"Atomic\"]\n\n1. e4 *" to "only standard chess")) {
            assertTrue(assertThrows(LunaError::class.java) { import(text) }.message!!.contains(message))
        }
        assertEquals(listOf("Chapter 1", "Chapter 2"), import("1. e4 *\n\n1. d4 *").map { it.title })
    }

    @Test fun drawingsAreCheckedAndDeduplicated() {
        val shapes = PrepTrees.shapes("[%cal Ge2e4,Rd1d8,Ze8e9,Ge2e4] [%csl Yd4,Bf5]")
        assertEquals(4, shapes.size); assertEquals(shapes, PrepTrees.shapes(PrepTrees.shapesPgn(shapes)))
    }

    @Test fun addingMovesKeepsWhatIsThereAndTagsOnlyWhatIsNew() {
        val chapter = import(pgn).single()
        val more = PrepTrees.add(chapter.children, START_FEN, listOf("e2e4", "e7e5", "f1c4"), PrepStatus.ENGINE)
        val e5 = PrepTrees.nodeAt(more, listOf("e2e4", "e7e5"))!!
        assertEquals("Centre", more[0].comment); assertNull(e5.status); assertEquals(listOf("Nf3", "Bc4"), e5.children.map { it.san }); assertEquals("engine", e5.children[1].status)
        assertThrows(LunaError::class.java) { PrepTrees.add(chapter.children, START_FEN, listOf("e2e4", "e2e5")) }
        assertEquals("e5 can be found by its position", listOf("e2e4", "e7e5"), chapter.pathTo(PrepFen.key(e5.fen))); assertNull(chapter.pathTo("nowhere"))
        assertEquals(emptyList<String>(), chapter.pathTo(PrepFen.key(START_FEN)))
    }

    @Test fun positionsAreTheSameWhateverTheCountersOrAnIdleEnPassantSquare() {
        val e4 = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq"
        assertEquals(PrepFen.normalized("$e4 - 17 40"), PrepFen.normalized("$e4 e3 0 1"))
        val ep = "rnbqkbnr/ppp1pppp/8/3pP3/8/8/PPPP1PPP/RNBQKBNR w KQkq"
        assertNotEquals(PrepFen.normalized("$ep d6 0 3"), PrepFen.normalized("$ep - 0 3"))
    }

    @Test fun onlyChosenMovesAreTheRepertoire() {
        var children = PrepTrees.add(emptyList(), START_FEN, listOf("e2e4"))
        for ((move, status) in listOf("d2d4" to "engine", "c2c4" to "practice", "g1f3" to "repertoire", "b2b3" to "theory", "g2g3" to "transposition")) children = PrepTrees.add(children, START_FEN, listOf(move), status)
        val key = PrepFen.key(START_FEN)
        val repertoire = Repertoire(listOf(Chapter("w", "s", "W", Color.WHITE, START_FEN, children), Chapter("n", "s", "N", null, START_FEN, PrepTrees.add(emptyList(), START_FEN, listOf("a2a3")))))
        assertEquals(setOf("e2e4", "g1f3", "b2b3"), repertoire.own(Color.WHITE, key)); assertEquals(setOf("e2e4", "d2d4", "g1f3", "b2b3"), repertoire.prepared(null, key))
        assertTrue(repertoire.own(Color.BLACK, key).isEmpty())
    }

    // ---- Memory ----

    @Test fun ownMistakesDeviationsAndTheoryAreFlagged() {
        val mine = Repertoire(listOf(Chapter("c", "s", "C", Color.WHITE, START_FEN, PrepTrees.add(emptyList(), START_FEN, listOf("e2e4")))))
        val pending = Memories.observe("a", null, START_FEN, "b1a3", Color.WHITE, book, mine, Observation.PRACTICE, "a", 1)
        assertNull(pending.classification); assertNull(pending.loss)
        assertEquals(listOf(PrepFlags.LEFT_THEORY, PrepFlags.DEVIATION), pending.flags)
        val after = Position.start().play("b1a3").fen()
        val judged = Memories.assess(pending, result(START_FEN, 75.0, "e2e4"), result(after, 20.0))
        assertEquals("blunder", judged.classification); assertEquals(55.0, judged.loss!!, 1e-9)
        assertEquals(pending.flags + PrepFlags.MISTAKE, judged.flags); assertEquals("e2e4", judged.bestMove); assertEquals(listOf("e2e4"), judged.accepted)
        assertFalse("a second verdict replaces the first", PrepFlags.MISTAKE in Memories.assess(judged, result(START_FEN, 75.0), result(after, 70.0)).flags)
        val better = Memories.assess(pending.copy(id = "b", createdAt = 3), result(START_FEN, 75.0), result(after, 60.0))
        val row = Memories.summarize(listOf(better, judged)) { it.flags.isNotEmpty() }
        assertEquals(2, row.seen); assertEquals(2, row.errors); assertEquals("improving", row.trend); assertEquals(3L, row.lastSeen); assertEquals("b", row.last.id)
        assertEquals("worsening", Memories.summarize(listOf(judged, better)) { true }.trend); assertEquals("unknown", Memories.summarize(listOf(pending)) { true }.trend)
        assertTrue(Memories.observe("c", null, START_FEN, "e2e4", Color.WHITE, book, mine, Observation.PRACTICE, "c", 1).flags.isEmpty())
    }

    @Test fun anOpponentsMoveIsASurpriseNotAMistake() {
        val seen = Memories.observe("a", null, START_FEN, "b1a3", Color.BLACK, book, none, Observation.PRACTICE, "a", 1)
        val judged = Memories.assess(seen, result(START_FEN, 75.0), result(Position.start().play("b1a3").fen(), 10.0))
        assertEquals(listOf(PrepFlags.LEFT_THEORY, PrepFlags.SURPRISE), judged.flags)
    }

    // ---- Exploring ----

    private val black = Chapter("c", "s", "Test", Color.BLACK, START_FEN)
    private fun run(start: Exploration, chapter: Chapter, most: Int = 99, search: (String) -> AnalysisResult = ::lines): Exploration {
        var e = start
        repeat(most) {
            e = Explorer.skipSeen(e)
            val item = e.next ?: return e
            e = Explorer.finish(e, chapter, search(Explorer.positionAt(e.initialFen, item.path).fen()), noBook, none)
        }
        return e
    }

    @Test fun exploringIsBoundedAndSaysWhatStandsOut() {
        val done = run(Explorer.start("x", black, emptyList(), ExploreOptions(maxPositions = 3, maxPlies = 2)), black)
        assertEquals(3, done.results.size); assertNull(done.next); assertEquals(emptyList<String>(), done.start)
        val first = done.results[0].insights.map { it.kind }
        assertTrue(first.containsAll(listOf("critical", "novelty", "surprise")))
        assertEquals(1, done.frontier.count { it.heuristic && it.path.size == 1 } + done.results.count { r -> r.insights.any { it.source == "heuristic" } })
        assertThrows(LunaError::class.java) { Explorer.start("x", black, listOf("e2e4"), ExploreOptions()) }
    }

    @Test fun exploringGoesOnWhereItStoppedAndSkipsTranspositions() {
        val searched = ArrayList<String>()
        val options = ExploreOptions(maxPositions = 6)
        val search = { fen: String -> searched += PrepFen.key(fen); lines(fen) }
        val half = run(Explorer.start("x", black, emptyList(), options), black, most = 1, search)
        assertEquals(1, half.results.size); assertTrue(half.frontier.isNotEmpty())
        val done = run(half, black, search = search)
        assertEquals(6, done.results.size); assertEquals("nothing is searched twice", searched.distinct(), searched)
        val again = Explorer.skipSeen(done.copy(frontier = listOf(Frontier(emptyList(), 0))))
        assertTrue(again.frontier.isEmpty())
    }

    @Test fun graftsKeepNotesAndRefuseIllegalLines() {
        val options = ExploreOptions()
        val found = Explored(emptyList(), lines(START_FEN), emptyList())
        val merged = Explorer.graft(black, found, options, 0)
        assertEquals(2, merged.children.size); assertTrue(merged.children.all { it.status == "engine" })
        val noted = merged.copy(children = merged.children.mapIndexed { i, n -> if (i == 0) n.copy(comment = "My plan") else n })
        assertEquals(noted.children, Explorer.graft(noted, found, options, 0).children)
        assertTrue("no plies are left", Explorer.graft(black, found, options, options.maxPlies).children.isEmpty())
        val bad = found.copy(analysis = found.analysis.copy(lines = listOf(found.analysis.lines[0].copy(pvUci = listOf("e2e5")))))
        assertThrows(LunaError::class.java) { Explorer.graft(black, bad, options, 0) }
    }

    @Test fun engineLinesJoinTheChaptersOwn() {
        val chapter = import("1. e4 e5 2. Nf3 Nc6 3. Bb5 (3. Bc4 Bc5) 3... a6 *").single()
        val at = listOf("e2e4", "e7e5", "g1f3", "b8c6")
        val position = Explorer.positionAt(START_FEN, at)
        fun line(rank: Int, cp: Int, vararg uci: String): Line {
            var p = position
            val sans = uci.map { u -> p.legalMoves().first { it.uci == u }.san.also { p = p.play(u) } }
            return Line(rank, position.legalMoves().first { it.uci == uci[0] }, Score(cp, null, 50.0), 18, uci.toList(), sans)
        }
        val analysis = AnalysisResult(position.fen(), 18, 3, "t", null, null, null, listOf(line(1, 30, "f1b5", "a7a6"), line(2, 20, "d2d4", "e5d4", "f3d4"), line(3, 10, "f1c4", "f8c5")))
        val group = Variations.groups(chapter, at, noBook, listOf(Explored(at, analysis, emptyList()))).first()
        assertEquals("after 1.e4 e5 2.Nf3 Nc6", group.after)
        assertEquals("the same end is shown once", listOf("study:Bb5", "study:Bc4", "engine:d4"), group.branches.map { "${it.source}:${it.sans[0]}" })
        assertEquals(20, group.branches.last().score!!.cp)
    }
}
