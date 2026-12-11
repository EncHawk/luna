package app.luna.chess.integration

import androidx.lifecycle.SavedStateHandle
import app.luna.chess.VmTest
import app.luna.chess.core.FenCodes
import app.luna.chess.core.FenResult
import app.luna.chess.core.PgnResult
import app.luna.chess.core.fake.FakeChessGame
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.tree.PgnImport
import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.ui.analyze.AnalyzeViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** I1: the `:coach`-backed [CoachChessGame] honours the `:core` ChessGame contract the screens rely on. */
class CoachChessGameTest {
    private val coach = CoachChessGame()
    private val fake = FakeChessGame()

    /** Positions where the fake rules are known to be exact (perft-checked), so both cores must agree. */
    private val parityFens = listOf(
        "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
        "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1", // Kiwipete
        "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1", // perft position 3
        "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", // back-rank mate in one
        "rnbqkbnr/ppp1p1pp/8/3pPp2/8/8/PPPP1PPP/RNBQKBNR w KQkq f6 0 3", // en passant available
        "8/P6k/8/8/8/8/6K1/8 w - - 0 1", // promotion
        "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1", // checkmate
        "7k/5Q2/6K1/8/8/8/8/8 b - - 0 1", // stalemate
    )

    @Test fun startPositionMatchesTheFake() {
        assertEquals(fake.startFen, coach.startFen)
    }

    @Test fun viewsAgreeWithTheFakeRules() {
        for (fen in parityFens) {
            val a = coach.view(fen)
            val b = fake.view(fen)
            assertEquals("fen $fen", b.fen, a.fen)
            assertEquals("legal moves $fen", b.legalMoves.map { it.uci }.toSet(), a.legalMoves.map { it.uci }.toSet())
            assertEquals("SAN $fen", b.legalMoves.associate { it.uci to it.san }, a.legalMoves.associate { it.uci to it.san })
            assertEquals("board $fen", b.board, a.board)
            assertEquals("turn $fen", b.turn, a.turn)
            assertEquals("check $fen", b.inCheck, a.inCheck)
            assertEquals("status $fen", b.status, a.status)
            assertEquals("material $fen", b.material, a.material)
        }
        assertEquals(GameStatus.CHECKMATE, coach.view("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1").status)
        assertEquals(GameStatus.STALEMATE, coach.view("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1").status)
    }

    @Test fun moveFlagsAndCapturedPieces() {
        val ep = coach.view("rnbqkbnr/ppp1p1pp/8/3pPp2/8/8/PPPP1PPP/RNBQKBNR w KQkq f6 0 3").legalMoves.first { it.uci == "e5f6" }
        assertTrue(ep.capture); assertEquals(PieceType.PAWN, ep.captured)
        val mate = coach.view("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1").legalMoves.first { it.uci == "d1d8" }
        assertEquals("Rd8#", mate.san); assertTrue(mate.check); assertTrue(mate.mate); assertNull(mate.captured)
        val castle = coach.view("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1").legalMoves.first { it.uci == "e1g1" }
        assertTrue(castle.castle); assertEquals("O-O", castle.san)
        val rank = coach.view("8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1").ranks
        assertEquals(listOf("8", "2p5", "3p4", "KP5r", "1R3p1k", "8", "4P1P1", "8"), rank)
    }

    @Test fun playReturnsTheNextViewOrNullWhenIllegal() {
        val after = coach.play(coach.startFen, "e2e4")!!
        assertEquals("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1", after.fen)
        assertEquals("e4", after.lastMove?.san)
        assertEquals(Side.BLACK, after.turn)
        assertNull("illegal_move becomes null", coach.play(coach.startFen, "e2e5"))
        assertNull(coach.play(coach.startFen, "zz"))
        val promoted = coach.play("8/P6k/8/8/8/8/6K1/8 w - - 0 1", "a7a8q")!!
        assertEquals(PieceType.QUEEN, promoted.lastMove?.promotion)
        assertEquals(PieceType.QUEEN, promoted.board[56]?.type)
        val ep = coach.play("rnbqkbnr/ppp1p1pp/8/3pPp2/8/8/PPPP1PPP/RNBQKBNR w KQkq f6 0 3", "e5f6")!!
        assertNull("the captured pawn leaves f5", ep.board[37])
        try { coach.play("not a fen", "e2e4"); fail("a broken FEN is a programming error") } catch (_: IllegalArgumentException) {}
    }

    @Test fun fenImportUsesTheDesktopCodes() {
        val loose = coach.parseFen("8/8/8/4k3/8/8/8/4K3") as FenResult.Ok
        assertEquals("8/8/8/4k3/8/8/8/4K3 w - - 0 1", loose.fen)
        assertEquals(listOf(FenCodes.ASSUMED_DEFAULTS), loose.warningCodes)
        assertEquals(loose.warnings.size, loose.warningCodes.size)

        val repaired = coach.parseFen("r3k2r/8/8/8/8/8/8/4K3 w KQkq - 0 1") as FenResult.Ok
        assertTrue(FenCodes.REMOVED_CASTLING in repaired.warningCodes)
        assertEquals(FenCodes.BAD_CASTLING, (coach.parseFen("r3k2r/8/8/8/8/8/8/4K3 w KQkq - 0 1", strict = true) as FenResult.Error).code)
        assertEquals(FenCodes.FIELD_COUNT, (coach.parseFen("8/8/8/4k3/8/8/8/4K3", strict = true) as FenResult.Error).code)
        assertEquals(FenCodes.FIELD_COUNT, (coach.parseFen("${coach.startFen}\n", strict = true) as FenResult.Error).code)
        assertEquals(FenCodes.KINGS, (coach.parseFen("8/8/8/8/8/8/8/8 w - - 0 1") as FenResult.Error).code)
        assertEquals(FenCodes.BAD_TURN, (coach.parseFen("4k3/8/8/8/8/8/8/4K3 x - - 0 1") as FenResult.Error).code)
        assertTrue(coach.parseFen("") is FenResult.Error)

        assertEquals(coach.startFen, (coach.parseFen("startpos") as FenResult.Ok).fen)
        assertEquals(coach.startFen, (coach.parseFen(coach.startFen, strict = true) as FenResult.Ok).fen)
        val url = coach.parseFen("https://lichess.org/analysis/8/8/8/4k3/8/8/8/4K3_w_-_-_0_1") as FenResult.Ok
        assertEquals("8/8/8/4k3/8/8/8/4K3 w - - 0 1", url.fen)
    }

    @Test fun viewRejectsWhatParseFenRejects() {
        try { coach.view("8/8/8/8/8/8/8/8 w - - 0 1"); fail("no kings") } catch (_: IllegalArgumentException) {}
    }

    @Test fun parsePgnIsTheDesktopGameImport() {
        val ok = coach.parsePgn("[White \"A\"]\n[Black \"B\"]\n\n1. e4 e5 (1... c5) 2. Nf3 Nc6 3. Bb5 a6 *") as PgnResult.Ok
        assertEquals("A", ok.headers["White"])
        assertEquals("seven-tag roster defaults", "?", ok.headers["Event"])
        assertEquals("side lines are skipped", listOf("e4", "e5", "Nf3", "Nc6", "Bb5", "a6"), ok.moves.map { it.san })
        assertEquals(listOf("e2e4", "e7e5"), ok.moves.take(2).map { it.uci })
        assertEquals(coach.play(coach.startFen, "e2e4")!!.fen, ok.moves.first().fenAfter)

        val setUp = "[SetUp \"1\"]\n[FEN \"6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1\"]\n\n1. Rd8# 1-0"
        val fromFen = coach.parsePgn(setUp) as PgnResult.Ok
        assertEquals("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", fromFen.initialFen)
        assertEquals("Rd8#", fromFen.moves.single().san)
        assertTrue("desktop: FEN requires SetUp 1", coach.parsePgn("[FEN \"6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1\"]\n\n1. Rd8# 1-0") is PgnResult.Error)
        assertTrue(coach.parsePgn("1. e4 e5 2. Ke3") is PgnResult.Error)
        assertTrue("half a token is not a move", coach.parsePgn("1. e4 e5 2. Nf3x *") is PgnResult.Error)
        assertTrue(coach.parsePgn("") is PgnResult.Error)
    }

    @Test fun importPgnTreeKeepsSideLinesCommentsAndNags() {
        val pgn = "[White \"A\"]\n\n1. e4 {King pawn} e5 $1 (1... c5 2. Nf3 (2. c3) d6) 2. Nf3 $14 Nc6?? 3. Bb5 1-0"
        val r = coach.importPgnTree(pgn) as PgnImport.Ok
        val t = r.tree
        assertEquals(coach.startFen, t.rootFen)
        assertEquals(listOf("e4", "e5", "Nf3", "Nc6", "Bb5"), t.mainline.map { t.node(it).san })
        val (e4, e5, nf3, nc6) = t.mainline
        assertEquals("King pawn", t.node(e4).comment)
        assertEquals(setOf(Nag.GOOD), t.node(e5).nags)
        assertEquals("NAG 14 has no glyph in the UI and is dropped", emptySet<Nag>(), t.node(nf3).nags)
        assertEquals(setOf(Nag.BLUNDER), t.node(nc6).nags)
        val c5 = t.node(e4).children[1]
        assertEquals("c5", t.node(c5).san)
        assertEquals("nested side line", listOf("Nf3", "c3"), t.node(c5).children.map { t.node(it).san })
        assertEquals(listOf("d6"), t.node(t.node(c5).children.first()).children.map { t.node(it).san })
        assertEquals("1-0", r.result)
        assertEquals("A", r.headers["White"])
        assertTrue(r.warnings.isEmpty())

        val two = coach.importPgnTree("1. e4 *\n\n1. d4 *") as PgnImport.Ok
        assertEquals(listOf("Loaded the first of 2 games"), two.warnings)
        assertTrue(coach.importPgnTree("1. e4 e5 2. Ke3") is PgnImport.Error)
        assertTrue(coach.importPgnTree("") is PgnImport.Error)
    }

    @Test fun openingNamesComeFromTheBundledTable() {
        assertEquals(Opening("C60", "Ruy Lopez"), coach.opening(listOf("e4", "e5", "Nf3", "Nc6", "Bb5")))
        assertEquals(Opening("C70", "Ruy Lopez: Morphy Defense"), coach.opening(listOf("e4", "e5", "Nf3", "Nc6", "Bb5", "a6")))
        assertEquals("check marks are ignored", Opening("B00", "King's Pawn Game"), coach.opening(listOf("e4+")))
        assertEquals("keyed by position, so transpositions are named",
            Opening("C44", "King's Knight Opening: Normal Variation"), coach.opening(listOf("Nf3", "Nc6", "e4", "e5")))
        assertNull("the start position has no name", coach.opening(emptyList()))
        assertNull(CoachChessGame(openingTable = { null }).opening(listOf("e4")))
    }

    @Test fun openingLookupReusesThePreviousLineCorrectly() {
        val lines = listOf(
            listOf("e4", "e5", "Nf3", "Nc6", "Bb5", "a6"),
            listOf("e4", "e5", "Nf3", "Nc6", "Bb5"),
            listOf("e4", "e5", "Nf3", "Nc6", "Bc4"),
            listOf("e4", "c5"),
            listOf("d4", "d5", "c4"),
            listOf("e4", "e5", "Nf3", "Nc6", "Bb5", "a6", "Ba4", "Nf6", "O-O"),
            listOf("e4", "e5", "Qh5", "Zz9", "Nc6"), // an unreadable SAN ends the line
            emptyList(),
        )
        val scrubbing = CoachChessGame()
        for (line in lines) assertEquals("line $line", CoachChessGame().opening(line), scrubbing.opening(line))
    }

    @Test fun viewsAreCached() {
        assertSame(coach.view(coach.startFen), coach.view(coach.startFen))
    }

    @Test fun containerBindings() {
        assertTrue(FakeAppContainer(chessBinding = ChessBinding.COACH).chess is CoachChessGame)
        assertFalse("the fake stays the default fallback", FakeAppContainer().chess is CoachChessGame)
    }
}

/** The Analyze screen's tree, FEN and PGN flows on the `:coach` binding. */
@OptIn(ExperimentalCoroutinesApi::class)
class CoachBindingAnalyzeTest : VmTest() {
    private fun coachContainer() = FakeAppContainer(
        FakeLuna(dispatcher, CoroutineScope(SupervisorJob() + dispatcher), stepMillis = 1),
        chessBinding = ChessBinding.COACH,
    )

    @Test fun movesVariationsFenAndPgn() = test {
        val vm = AnalyzeViewModel(coachContainer(), SavedStateHandle()); advanceUntilIdle()
        vm.playMove("e2e4"); vm.playMove("e7e5"); vm.step(-1); vm.playMove("c7c5"); advanceUntilIdle()
        val s = vm.state.value
        assertEquals(2, s.tree.node(s.tree.mainline.first()).children.size)
        assertEquals("the board never flips after a move", Side.WHITE, s.orientation)
        assertFalse(vm.playInput("Qh8"))
        assertTrue(vm.playInput("Nf3"))

        vm.loadFen("8/8/8/4k3/8/8/8/4K3"); advanceUntilIdle()
        assertEquals("8/8/8/4k3/8/8/8/4K3 w - - 0 1", vm.state.value.view.fen)
        assertTrue(vm.state.value.warnings.isNotEmpty())
        vm.loadFen("not a fen"); assertNotNull(vm.state.value.fenError)

        assertNull(vm.loadPgn("1. e4 e5 (1... c5 2. Nf3) 2. Nf3 Nc6 *"))
        assertEquals(4, vm.state.value.tree.mainline.size)
        assertTrue("(1... c5 2. Nf3)" in vm.exportPgn())

        assertNull(vm.loadPgn("1. e4 {best by test} e5 $2 *\n\n1. d4 *"))
        val t = vm.state.value.tree
        assertEquals("best by test", t.node(t.mainline.first()).comment)
        assertEquals(listOf("Loaded the first of 2 games"), vm.state.value.warnings)
        assertNotNull(vm.loadPgn("1. e4 e5 2. Ke3"))
    }
}
