package app.luna.chess.core

import app.luna.chess.core.fake.FakeLuna
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FakeDailyPuzzlesTest {
    @Test fun followedGamesBecomePuzzlesTheDeckGrades() = runTest {
        val luna = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)
        val daily = luna.daily
        assertTrue(daily.today().puzzles.isEmpty())
        daily.follow(GameSite.LICHESS, "luna-learner"); daily.sync()
        val s = daily.state.value
        assertEquals(DailyPhase.IDLE, s.phase); assertEquals(3, s.newGames); assertTrue(s.newPuzzles > 0)
        val set = daily.today()
        assertTrue(set.puzzles.size in 5..DailyPuzzles.PUZZLES_PER_DAY); assertEquals(0, set.answered)
        set.puzzles.forEach { assertTrue(luna.chess.view(it.card.fen).legalMoves.isNotEmpty()) }

        val first = set.next!!.card
        val right = luna.deck.grade(first.id, luna.chess.view(first.fen).legalMoves.first().uci).correct
        val after = daily.today()
        assertEquals(right, after.puzzles.first { it.card.id == first.id }.solved)
        assertEquals("the same set all day", set.puzzles.map { it.card.id }, after.puzzles.map { it.card.id })
        assertEquals(1, daily.state.value.streakDays); assertEquals(1, daily.memory().maxOf { it.attempts })
    }

    @Test fun failuresAreSaidWhereTheyHappen() = runTest {
        val daily = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1).daily
        assertTrue(runCatching { daily.follow(GameSite.CHESSCOM, "nobody") }.exceptionOrNull() is IllegalArgumentException)
        daily.follow(GameSite.CHESSCOM, "luna-learner"); advanceUntilIdle()
        daily.offline = true; daily.sync()
        assertEquals("No internet connection", daily.state.value.players.single().error)
        assertTrue(runCatching { daily.follow(GameSite.LICHESS, "other") }.exceptionOrNull() is IOException)
        daily.offline = false; daily.sync(); assertNull(daily.state.value.players.single().error)
        daily.unfollow(daily.state.value.players.single()); assertTrue(daily.state.value.players.isEmpty())
        assertTrue("the puzzles stay", daily.today().puzzles.isNotEmpty())
    }
}
