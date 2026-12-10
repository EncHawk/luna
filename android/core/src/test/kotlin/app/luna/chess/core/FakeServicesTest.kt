package app.luna.chess.core

import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.core.fake.SampleData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FakeServicesTest {

    @Test fun engineStreamsEveryDepthAndFindsMate() = runTest {
        val luna = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)
        val updates = luna.engine.analyze("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", depth = 5, multiPv = 2).toList()
        assertEquals((1..5).toList(), updates.map { it.depth })
        assertEquals("Rd8#", updates.last().lines.first().move.san)
        assertEquals(2, updates.last().lines.size)
    }

    @Test fun narrationStreamsTokensThenDone() = runTest {
        val luna = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)
        val events = luna.narrator.explain(ExplainRequest(luna.chess.startFen, QuestionType.WHY_BEST, app.luna.chess.core.model.Level.BEGINNER)).toList()
        val done = events.last() as NarrationEvent.Done
        val streamed = events.filterIsInstance<NarrationEvent.Token>().joinToString("") { it.text }
        assertEquals(done.text, streamed)
        assertTrue(events.any { it is NarrationEvent.Claims })
    }

    @Test fun reviewFlagsTheLearnerBlunderAndMakesCards() = runTest {
        val luna = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)
        val id = luna.reviews.startReview(SampleData.LEARNER.id)
        val review = luna.reviews.review(id).last()
        assertEquals(ReviewStatus.DONE, review.status)
        assertEquals(7, review.plies.size)
        val nf6 = review.plies.first { it.san == "Nf6" }
        assertTrue("Nf6 should be an error, was ${nf6.classification}", nf6.classification.isError)
        val made = luna.deck.makeCardsFromReview(id)
        assertTrue(made.created + made.skipped >= 1)
    }

    @Test fun deckGradesAndReschedules() = runTest {
        val luna = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)
        val due = luna.deck.dueCards()
        assertEquals(4, due.size)
        val backRank = due.first { it.source == "Back-rank drill" }
        val grade = luna.deck.grade(backRank.id, "d1d8")
        assertTrue(grade.correct)
        assertEquals(3, luna.deck.dueCards().size)
    }

    @Test fun socraticHintsLowerTheCapAndRevealGrades() = runTest {
        val luna = FakeLuna(StandardTestDispatcher(testScheduler), backgroundScope, stepMillis = 1)
        val round = luna.socratic.start(SocraticSource.FromFen("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1"))
        val hint = luna.socratic.hint(round.handleId)
        assertEquals(80, hint.scoreCap)
        val result = luna.socratic.guess(round.handleId, "d1d8")
        assertEquals("Rd8#", result.bestMove.san)
        assertTrue(result.accepted)
        assertEquals(80, result.score)
    }
}
