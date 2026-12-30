package app.luna.chess

import app.luna.chess.core.CardGrade
import app.luna.chess.core.DailyPhase
import app.luna.chess.core.DailyPuzzle
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.DailySet
import app.luna.chess.core.DailyState
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.FollowedPlayer
import app.luna.chess.core.GameSite
import app.luna.chess.core.PuzzleReason
import app.luna.chess.core.ThemeMemory
import app.luna.chess.core.fake.SampleData
import app.luna.chess.core.model.Move
import app.luna.chess.core.model.ThemeTag
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.daily.DailyPage
import app.luna.chess.ui.daily.DailySheet
import app.luna.chess.ui.daily.DailyText
import app.luna.chess.ui.daily.DailyViewModel
import app.luna.chess.ui.luna.Speaker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneOffset

/** A [DailyPuzzles] the test sets by hand. */
class ScriptedDaily(vararg puzzles: DailyPuzzle) : DailyPuzzles {
    override val state = MutableStateFlow(DailyState(players = listOf(FollowedPlayer(GameSite.LICHESS, "luna-learner"))))
    var set = DailySet(puzzles.toList())
    var themes = emptyList<ThemeMemory>()
    var failure: Throwable? = null
    var onFollow: suspend (FollowedPlayer) -> Unit = { p -> state.update { it.copy(players = it.players + p) } }
    var beforeToday: suspend () -> Unit = {}
    var syncs = 0
    override suspend fun follow(site: GameSite, username: String) = onFollow(FollowedPlayer(site, username))
    override suspend fun unfollow(player: FollowedPlayer) = state.update { it.copy(players = it.players - player) }
    override suspend fun sync() { syncs++ }
    override suspend fun syncIfDue() = Unit
    override suspend fun today(): DailySet { val read = set; beforeToday(); failure?.let { throw it }; return read }
    override suspend fun memory() = themes
    fun solve(id: String, right: Boolean) { set = DailySet(set.puzzles.map { if (it.card.id == id) it.copy(solved = right) else it }) }
}

/** The fake deck, remembering what it was asked; the scripted day learns the answers from it like the real service. */
class RecordingDeck(private val deck: DeckRepository, private val daily: ScriptedDaily, private val takesMillis: Long = 10) : DeckRepository by deck {
    data class Asked(val id: String, val uci: String, val elapsedMs: Long, val hints: Int)
    val asked = ArrayList<Asked>()
    var failure: Throwable? = null
    override suspend fun grade(cardId: String, uci: String, elapsedMs: Long, hintsUsed: Int): CardGrade {
        asked += Asked(cardId, uci, elapsedMs, hintsUsed)
        delay(takesMillis)
        failure?.let { throw it }
        return deck.grade(cardId, uci, elapsedMs, hintsUsed).also { daily.solve(cardId, it.correct) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class DailyViewModelTest : VmTest() {
    private val daily = ScriptedDaily()
    private lateinit var deck: RecordingDeck
    private var clock = 0L

    /** Today: the four seeded deck cards, unless the test wants fewer. */
    private suspend fun TestScope.open(count: Int = 4): DailyViewModel {
        val cards = container.deck.dueCards().take(count)
        daily.set = DailySet(cards.mapIndexed { i, card -> DailyPuzzle(card, PuzzleReason.entries[i % 4]) })
        return vm().also { it.visible(true); advanceUntilIdle() }
    }
    private fun vm(): DailyViewModel {
        deck = RecordingDeck(container.deck, daily)
        val fake = container
        return DailyViewModel(object : AppContainer by fake { override val daily = this@DailyViewModelTest.daily; override val deck = this@DailyViewModelTest.deck }) { clock }
    }
    private suspend fun ranked(vm: DailyViewModel): List<Move> {
        var moves = emptyList<Move>()
        container.engine.analyze(vm.state.value.current!!.card.fen, 1, 99).collect { u -> moves = u.lines.map { it.move } }
        return moves
    }

    @Test fun nobodyFollowedAsksForANameAndExplainsWhatIsWrongWithIt() = test {
        daily.state.value = DailyState()
        val vm = vm(); advanceUntilIdle()
        assertEquals(DailyPage.FOLLOW, vm.state.value.page)
        vm.follow(); assertNull("an empty name asks nobody", vm.state.value.checking)

        daily.onFollow = { throw IllegalArgumentException("No player called x on Lichess") }
        vm.setUsername("x"); vm.follow(); vm.follow(); assertNotNull(vm.state.value.checking); advanceUntilIdle()
        assertEquals("No player called x on Lichess", vm.state.value.followError)
        assertEquals("the name stays to be corrected", "x", vm.state.value.username)
        vm.setUsername("xy"); assertNull(vm.state.value.followError)

        val names = ArrayList<FollowedPlayer>()
        daily.onFollow = { p -> names += p; daily.state.update { it.copy(players = it.players + p) } }
        vm.setSite(GameSite.CHESSCOM); vm.setUsername(" https://www.chess.com/member/Luna-Learner/ "); vm.follow(); advanceUntilIdle()
        assertEquals(listOf(FollowedPlayer(GameSite.CHESSCOM, "Luna-Learner")), names)
        assertEquals("", vm.state.value.username); assertEquals(DailyPage.EMPTY, vm.state.value.page)

        vm.setUsername("@luna-learner"); vm.follow(); advanceUntilIdle()
        assertEquals("You already follow luna-learner.", vm.state.value.followError); assertEquals(1, names.size)
        vm.setSite(GameSite.LICHESS); vm.follow(); advanceUntilIdle()
        assertEquals("the same name on the other site is another player", 2, names.size)
        vm.setUsername("https://lichess.org/@/Someone/all"); vm.setSite(GameSite.CHESSCOM); vm.follow(); advanceUntilIdle()
        assertEquals("a link says which site it is on", FollowedPlayer(GameSite.LICHESS, "Someone"), names.last())
        vm.setUsername("two words"); vm.follow(); advanceUntilIdle()
        assertEquals("Enter a Chess.com username", vm.state.value.followError); assertEquals(3, names.size)
    }

    @Test fun theFormIsFreeAsSoonAsTheNameIsAccepted() = test {
        daily.state.value = DailyState()
        val analysis = CompletableDeferred<Unit>()
        daily.onFollow = { p -> daily.state.update { it.copy(players = it.players + p, phase = DailyPhase.ANALYSING) }; analysis.await() }
        val vm = vm(); advanceUntilIdle()
        vm.setUsername("luna-learner"); vm.follow(); advanceUntilIdle()
        assertNull(vm.state.value.checking); assertEquals("", vm.state.value.username)
        vm.setUsername("second"); analysis.complete(Unit); advanceUntilIdle()
        assertEquals("what is typed meanwhile stays", "second", vm.state.value.username)
    }

    @Test fun nothingGivesTheAnswerAwayBeforeItIsPlayed() = test {
        val vm = open()
        val s = vm.state.value
        assertEquals(DailyPage.PUZZLE, s.page); assertEquals(s.view!!.turn, s.orientation)
        vm.walk.step(1); advanceUntilIdle()
        assertFalse(vm.walk.state.value.away); assertFalse(vm.walk.state.value.canNext)
        vm.askLuna(); assertNull(vm.state.value.sheet); assertNull(vm.topic()); assertTrue(vm.chat.state.value.messages.isEmpty())
        assertNull(vm.state.value.result); assertNull(vm.state.value.reviewId)
    }

    @Test fun aMoveIsGradedOnceWithItsThinkingTime() = test {
        val vm = open()
        val card = vm.state.value.current!!.card
        val best = ranked(vm).first()
        vm.answer("a1a1"); assertFalse("an illegal move is no answer", vm.state.value.grading)
        clock += 7_000
        vm.visible(false); clock += 3_600_000; vm.visible(true)
        vm.open(DailySheet.MEMORY); clock += 60_000; vm.open(null)
        clock += 1_000
        vm.answer(best.uci); vm.answer(best.uci); vm.answer(ranked(vm).last().uci); vm.next(); advanceUntilIdle()
        assertEquals(listOf(RecordingDeck.Asked(card.id, best.uci, 8_000, 0)), deck.asked)
        val s = vm.state.value
        assertTrue(s.result!!.correct); assertEquals("Next waits for the grade", card, s.current!!.card)
        assertEquals(1, s.set.answered); assertEquals(1, s.set.correct)
        vm.answer(best.uci); advanceUntilIdle(); assertEquals("nor after it", 1, deck.asked.size)

        vm.walk.step(1); assertEquals("forward plays the best move", best.uci, vm.walk.state.value.run { tree!!.node(current).uci })
        vm.walk.step(-1); assertFalse(vm.walk.state.value.away)
        vm.walk.step(1); vm.next()
        assertFalse(vm.walk.state.value.away); assertNull(vm.walk.state.value.from); assertNull(vm.state.value.result)
        assertEquals(daily.set.puzzles[1].card, vm.state.value.current!!.card)
    }

    @Test fun aWrongAnswerShowsTheBestMoveAndLunaIsAskedAboutTheWrongOne() = test {
        val vm = open()
        val (best, worst) = ranked(vm).let { it.first() to it.last() }
        vm.answer(worst.uci); advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.result!!.correct); assertEquals(best.uci, s.result!!.bestMove.uci); assertEquals(worst.uci, s.guess!!.uci)
        assertEquals(false, s.set.puzzles.first().solved)
        vm.askLuna(); advanceUntilIdle()
        assertEquals(DailySheet.LUNA, vm.state.value.sheet)
        assertTrue(worst.san in vm.chat.state.value.messages.first { it.by == Speaker.PLAYER }.text)
        vm.next(); assertTrue(vm.chat.state.value.messages.isEmpty())
    }

    @Test fun aFailedGradeCanBeTriedAgain() = test {
        val vm = open()
        val best = ranked(vm).first()
        deck.failure = IOException("disk full")
        vm.answer(best.uci); advanceUntilIdle()
        val s = vm.state.value
        assertEquals("Your answer was not saved (disk full). Play your move again.", s.error)
        assertNull(s.guess); assertNull(s.result); assertTrue(s.open); assertEquals(0, s.set.answered)
        assertFalse(vm.walk.state.value.canNext)
        deck.failure = null
        vm.answer(best.uci); assertNull(vm.state.value.error); advanceUntilIdle()
        assertTrue(vm.state.value.result!!.correct); assertEquals(2, deck.asked.size)
    }

    @Test fun hintsAreCountedAndStopAtThree() = test {
        val vm = open()
        vm.hint(); vm.hint(); advanceUntilIdle(); assertEquals("one at a time", 1, vm.state.value.hints.size)
        repeat(4) { vm.hint(); advanceUntilIdle() }
        assertEquals(3, vm.state.value.hints.size); assertNull(vm.state.value.error)
        vm.answer(ranked(vm).first().uci); advanceUntilIdle()
        assertEquals(3, deck.asked.single().hints)
        vm.next(); assertTrue(vm.state.value.hints.isEmpty())
        vm.hint(); vm.answer(ranked(vm).first().uci); advanceUntilIdle()
        assertEquals("a hint that never came does not count", 0, deck.asked.last().hints); assertFalse(vm.state.value.hinting)
    }

    @Test fun laterPutsAPuzzleAtTheEndAndTheDayEnds() = test {
        val vm = open(count = 2)
        val (a, b) = daily.set.puzzles.map { it.card.id }
        vm.next(); assertEquals(b, vm.state.value.current!!.card.id)
        vm.next(); assertEquals("all put off: from the front again", a, vm.state.value.current!!.card.id)
        vm.answer(ranked(vm).first().uci); advanceUntilIdle(); vm.next()
        assertEquals(b, vm.state.value.current!!.card.id)
        vm.answer(ranked(vm).last().uci); advanceUntilIdle()
        assertEquals("the last answer stays to be read", DailyPage.PUZZLE, vm.state.value.page); assertNull(vm.state.value.set.next)
        vm.next(); assertEquals(DailyPage.DONE, vm.state.value.page); assertEquals(1, vm.state.value.set.correct)
    }

    @Test fun aFinishedGameAddsPuzzlesWithoutTouchingTheOpenOne() = test {
        val vm = open(count = 1)
        val all = container.deck.dueCards()
        val first = vm.state.value.current!!
        vm.hint(); advanceUntilIdle()
        daily.set = DailySet(listOf(DailyPuzzle(all[2], PuzzleReason.NEW_GAME), first))
        daily.state.update { it.copy(phase = DailyPhase.ANALYSING, gamesDone = 1, gamesTotal = 6) }; advanceUntilIdle()
        assertEquals(2, vm.state.value.set.puzzles.size); assertEquals(first, vm.state.value.current); assertEquals(1, vm.state.value.hints.size)
        vm.answer(ranked(vm).first().uci); advanceUntilIdle()
        daily.state.update { it.copy(gamesDone = 2) }; advanceUntilIdle()
        assertNotNull("nor the answer being read", vm.state.value.result)
        vm.next(); assertEquals(all[2], vm.state.value.current!!.card)
    }

    @Test fun aNewDayStartsWhenTheScreenComesBack() = test {
        val vm = open(count = 1)
        val all = container.deck.dueCards()
        vm.answer(ranked(vm).first().uci); advanceUntilIdle(); vm.next()
        assertEquals(DailyPage.DONE, vm.state.value.page)
        vm.visible(false)
        daily.set = DailySet(listOf(DailyPuzzle(all[1], PuzzleReason.DUE)))
        vm.visible(true); advanceUntilIdle()
        assertEquals(all[1], vm.state.value.current!!.card); assertEquals(DailyPage.PUZZLE, vm.state.value.page)
        vm.visible(false); daily.set = DailySet(listOf(DailyPuzzle(all[2], PuzzleReason.DUE))); vm.visible(true); advanceUntilIdle()
        assertEquals("yesterday's open puzzle is not pulled away", all[1], vm.state.value.current!!.card)
        vm.next(); assertEquals(all[2], vm.state.value.current!!.card)
    }

    @Test fun aSetReadBeforeTheAnswerDoesNotUndoIt() = test {
        val vm = open()
        val gate = CompletableDeferred<Unit>()
        daily.beforeToday = { gate.await() }
        vm.answer(ranked(vm).first().uci); runCurrent()
        vm.refresh(); runCurrent() // reads the old set, and hangs
        testScheduler.advanceTimeBy(100); runCurrent()
        assertNotNull(vm.state.value.result)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals(1, vm.state.value.set.answered)
    }

    @Test fun withoutPlayersThePuzzlesAreStillThere() = test {
        val vm = open()
        vm.unfollow(daily.state.value.players.single()); advanceUntilIdle()
        assertEquals(DailyPage.FOLLOW, vm.state.value.page)
        vm.playAnyway(); assertEquals(DailyPage.PUZZLE, vm.state.value.page)
    }

    @Test fun aSetThatCannotBeReadOffersAnotherTry() = test {
        daily.failure = IOException("database is locked")
        val vm = vm(); advanceUntilIdle()
        assertEquals(DailyPage.LOADING, vm.state.value.page); assertEquals("database is locked", vm.state.value.loadError)
        daily.failure = null; vm.refresh(); advanceUntilIdle()
        assertEquals(DailyPage.EMPTY, vm.state.value.page); assertNull(vm.state.value.loadError)
        vm.sync(); advanceUntilIdle(); assertEquals(1, daily.syncs)
    }

    @Test fun theGameIsFoundByPlayersAndPosition() = test {
        val review = container.reviews.startReview(SampleData.LEARNER.id); advanceUntilIdle()
        val game = container.reviews.game(SampleData.LEARNER.id)!!
        val before = container.deck.dueCards().map { it.id }.toSet()
        container.deck.makeCardsFromReview(review)
        val made = container.deck.dueCards().filter { it.id !in before && it.ply != null }
        val card = made.firstOrNull() ?: container.deck.dueCards().first().copy(source = "${game.summary.white} – ${game.summary.black}, move 3", ply = 6, fen = game.plies[5].fenBefore)
        daily.set = DailySet(listOf(DailyPuzzle(card, PuzzleReason.NEW_GAME)))
        val vm = vm(); vm.visible(true); advanceUntilIdle()
        assertNull(vm.state.value.reviewId)
        vm.answer(vm.state.value.view!!.legalMoves.first().uci); advanceUntilIdle()
        assertEquals(review, vm.state.value.reviewId)
        vm.next(); assertNull(vm.state.value.reviewId)
    }

    @Test fun theWholeWayOnTheFakeServices() = test {
        val vm = DailyViewModel(container); vm.visible(true); advanceUntilIdle()
        assertEquals(DailyPage.FOLLOW, vm.state.value.page)
        vm.setUsername("nobody"); vm.follow(); advanceUntilIdle()
        assertEquals("No player called nobody on Lichess", vm.state.value.followError)
        vm.setUsername("luna-learner"); vm.follow(); advanceUntilIdle()
        val s = vm.state.value
        assertTrue("the reviewed games added puzzles", s.set.puzzles.any { it.reason == PuzzleReason.NEW_GAME })
        assertTrue(s.set.puzzles.size <= DailyPuzzles.PUZZLES_PER_DAY)
        while (vm.state.value.page == DailyPage.PUZZLE) {
            vm.answer(vm.state.value.view!!.legalMoves.first().uci); advanceUntilIdle()
            assertNotNull(vm.state.value.result); vm.next()
        }
        assertEquals(DailyPage.DONE, vm.state.value.page); assertEquals(s.set.puzzles.size, vm.state.value.set.answered)
        assertEquals(1, vm.state.value.daily.streakDays); assertTrue(vm.state.value.memory.any { it.attempts > 0 })
    }

    @Test fun wordsAreHonestAboutTimeAndNumbers() {
        val noon = 1_700_000_000_000L - 1_700_000_000_000L % 86_400_000 + 43_200_000
        val day = 86_400_000L
        fun back(ms: Long) = DailyText.comesBack(noon + ms, noon, ZoneOffset.UTC)
        assertEquals("Comes back in 10 minutes", back(600_000)); assertEquals("Comes back in a minute", back(-5))
        assertEquals("Comes back later today", back(3 * 3_600_000)); assertEquals("Comes back tomorrow", back(day)); assertEquals("Comes back in 6 days", back(6 * day))
        assertEquals("No games fetched yet", DailyText.fetched(null, noon)); assertEquals("Games fetched today at 12:00", DailyText.fetched(noon, noon + 1, ZoneOffset.UTC))
        assertEquals("Games fetched yesterday", DailyText.fetched(noon - day, noon, ZoneOffset.UTC))
        val busy = DailyState(phase = DailyPhase.ANALYSING, gamesDone = 1, gamesTotal = 6)
        assertEquals("Analysing game 2 of 6", DailyText.sync(busy, noon)); assertEquals("Analysing game 6 of 6", DailyText.sync(busy.copy(gamesDone = 6), noon))
        assertEquals("ann: No internet connection", DailyText.sync(DailyState(listOf(FollowedPlayer(GameSite.LICHESS, "ann", error = "No internet connection"))), noon))
        assertEquals("1 of 2 puzzles right · too early to see a trend", DailyText.answers(ThemeMemory(ThemeTag.MISSED_MATE, 1, 2, 1, null)))
        assertEquals("No puzzles answered yet", DailyText.answers(ThemeMemory(ThemeTag.MISSED_MATE, 1, 0, 0, null)))
        assertEquals("1 mistake in your games", DailyText.mistakes(ThemeMemory(ThemeTag.MISSED_MATE, 1, 0, 0, null)))
    }
}
