package app.luna.chess.core

import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.SampleData
import app.luna.chess.core.model.PieceType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The SPEC-ANDROID 2.1.1 needs, checked against the fakes so the real ports have an executable contract. */
@OptIn(ExperimentalCoroutinesApi::class)
class ContractTest {
    private fun TestScope.luna() = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)

    @Test fun fenStrictAndTolerantModesUseDesktopCodes() = runTest {
        val chess = luna().chess
        val loose = chess.parseFen("r3k2r/8/8/8/8/8/8/4K3 w KQkq - 0 0") as FenResult.Ok
        assertTrue(FenCodes.REMOVED_CASTLING in loose.warningCodes)
        assertTrue(FenCodes.FULLMOVE_ZERO in loose.warningCodes)
        assertEquals(loose.warnings.size, loose.warningCodes.size)
        assertEquals(FenCodes.BAD_COUNTER, (chess.parseFen("r3k2r/8/8/8/8/8/8/4K3 w kq - 0 0", strict = true) as FenResult.Error).code)
        assertEquals(FenCodes.BAD_CASTLING, (chess.parseFen("r3k2r/8/8/8/8/8/8/4K3 w KQkq - 0 1", strict = true) as FenResult.Error).code)
        assertEquals(FenCodes.FIELD_COUNT, (chess.parseFen("8/8/8/4k3/8/8/8/4K3", strict = true) as FenResult.Error).code)
        assertEquals(FenCodes.KINGS, (chess.parseFen("8/8/8/8/8/8/8/8 w - - 0 1") as FenResult.Error).code)
        assertEquals(FenCodes.RANK_COUNT, (chess.parseFen("8/8/8 w - - 0 1") as FenResult.Error).code)
        assertEquals(FenCodes.BAD_TURN, (chess.parseFen("4k3/8/8/8/8/8/8/4K3 x - - 0 1") as FenResult.Error).code)
        assertTrue(chess.parseFen(chess.startFen, strict = true) is FenResult.Ok)
    }

    @Test fun movesCarryTheCapturedPieceAndViewsHaveRankStrings() = runTest {
        val chess = luna().chess
        val view = chess.view("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1")
        assertEquals(PieceType.PAWN, view.legalMoves.first { it.uci == "e4d5" }.captured)
        assertNull(view.legalMoves.first { it.uci == "e4e5" }.captured)
        assertEquals(listOf("4k3", "8", "8", "3p4", "4P3", "8", "8", "4K3"), view.ranks)
    }

    @Test fun analysisEndsWithAFinalUpdateWithWdl() = runTest {
        val luna = luna()
        val updates = luna.engine.analyze(luna.chess.startFen, depth = 4, multiPv = 2).toList()
        assertEquals(listOf(false, false, false, true), updates.map { it.final })
        val wdl = updates.last().lines.first().score.wdl
        assertNotNull(wdl); assertEquals(1000, wdl!!.win + wdl.draw + wdl.loss)
        val mate = luna.engine.analyze("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1", 8, 1).toList()
        assertEquals(1, mate.size); assertTrue(mate.single().final)
        assertNotNull(luna.engine.status.value.version)
    }

    @Test fun playStrengthLadderAndBestMove() = runTest {
        val luna = luna()
        PlayStrength.LADDER.forEach { assertTrue(it.elo == null || it.elo in PlayStrength.ELO_RANGE) }
        try { PlayStrength("bad", elo = 1000); fail("Elo below 1320 must be rejected") } catch (_: IllegalArgumentException) {}
        try { PlayStrength("bad", skill = 3, maia = 1500); fail("Maia and Stockfish settings exclude each other") } catch (_: IllegalArgumentException) {}
        // Settings store the index: the nine first levels must never move.
        assertEquals(listOf("Level 1", "Level 2", "Level 3", "Level 4", "Elo 1400", "Elo 1700", "Elo 2000", "Elo 2400", "Full strength"), PlayStrength.LADDER.take(9).map { it.label })
        val groups = PlayStrength.GROUPS.map { (_, ids) -> ids.map { PlayStrength.LADDER[it].label } }
        assertEquals((1..8).map { "Level $it" }, groups[0])
        assertEquals("Full strength", groups[1].last())
        assertEquals(PlayStrength.MAIA_RATINGS.map { "Maia $it" }, groups[2])
        assertEquals("every opponent is offered once", PlayStrength.LADDER.indices.toList(), PlayStrength.GROUPS.flatMap { it.second }.sorted())
        val full = luna.engine.bestMove("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", PlayStrength.FULL)
        assertEquals("Rd8#", full?.san)
        assertNull(luna.engine.bestMove("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1", PlayStrength.LADDER.first()))
    }

    @Test fun lunaEmitsTheDesktopEventOrder() = runTest {
        val luna = luna()
        val events = luna.luna.talk(LunaRequest(luna.chess.startFen)).toList()
        assertEquals(listOf("Status", "Brief", "Token", "Done"), events.map { it::class.simpleName }.distinct())
        val done = events.last() as LunaEvent.Done
        assertEquals(done.text, events.filterIsInstance<LunaEvent.Token>().joinToString("") { it.text }.trim())
        done.links.forEach { assertEquals(it.san, done.text.substring(it.start, it.end)) }
    }

    @Test fun modelDownloadPausesResumesAndIsNotRepeated() = runTest {
        val store = app.luna.chess.core.fake.FakeModelStore(1, ModelState.MISSING)
        store.download()
        assertEquals(ModelState.READY, store.model.value.state)
        store.download(); assertEquals(ModelState.READY, store.model.value.state)
        store.delete(); assertEquals(ModelState.MISSING, store.model.value.state)
        val half = LunaModelState(store.model.value.info, ModelState.DOWNLOADING, bytes = store.model.value.info.sizeBytes / 2, bytesPerSecond = 1_000_000)
        assertEquals(0.5f, half.fraction, 0.001f); assertEquals(2650L, half.etaSeconds)
    }

    @Test fun reviewOptionsGetAndDelete() = runTest {
        val luna = luna()
        val id = luna.reviews.startReview(SampleData.LEARNER.id, ReviewOptions(depth = 12, multiPv = 1))
        val done = luna.reviews.review(id).last()
        assertEquals(1, done.startLines.size)
        assertEquals(done, luna.reviews.getReview(id))
        luna.reviews.deleteGame(SampleData.LEARNER.id)
        assertNull(luna.reviews.game(SampleData.LEARNER.id))
        assertNull(luna.reviews.getReview(id))
        assertTrue(luna.reviews.games.value.none { it.id == SampleData.LEARNER.id })
    }

    @Test fun hintedDeckAnswersComeBackSooner() = runTest {
        val luna = luna()
        val card = luna.deck.dueCards().first { it.source == "Back-rank drill" }
        assertEquals(1, luna.deck.grade(card.id, "d1d8", elapsedMs = 4_000, hintsUsed = 1).intervalDays)
    }

    @Test fun settingsAreClampedIncludingPhoneKeys() = runTest {
        val luna = luna()
        luna.settings.update { it.copy(engineThreads = 9, engineHashMb = 4, narratorIdleMinutes = 0, playLevel = 99, depth = 3) }
        val s = luna.settings.settings.value
        assertEquals(4, s.engineThreads); assertEquals(16, s.engineHashMb); assertEquals(1, s.narratorIdleMinutes)
        assertEquals(PlayStrength.LADDER.lastIndex, s.playLevel); assertEquals(8, s.depth)
        assertEquals(PlayStrength.LADDER.last(), s.playStrength)
    }

    @Test fun featureGates() {
        assertTrue(Feature.entries.all { AllEnabled.isEnabled(it) })
        assertTrue(PhoneV1Features.isEnabled(Feature.NETWORK))
        assertFalse(PhoneV1Features.isEnabled(Feature.HUMAN_MOVES))
        assertTrue(PhoneV1Features.isEnabled(Feature.MODEL_NARRATION))
    }
}
