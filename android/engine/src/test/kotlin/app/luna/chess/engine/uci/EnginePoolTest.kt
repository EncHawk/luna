package app.luna.chess.engine.uci

import app.luna.chess.engine.parity.Fixtures
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** parity/uci/pool.json scenarios (port of tests/unit/pool-cache.test.ts) plus Android's priority-0 preemption. */
class EnginePoolTest {
    private val scenarios = Fixtures.list(Fixtures.load("uci/pool.json")["scenarios"]).map(Fixtures::obj)
    private val pools = ArrayList<EnginePool>()

    private suspend fun pool(size: Int = 1, mode: String = "normal", preempt: Boolean = true): Pair<EnginePool, Fakes> {
        val fakes = Fakes(mode, size)
        return fakes.pool(preempt).also { pools += it } to fakes
    }

    @After
    fun killAll() = runBlocking { pools.forEach { it.kill() } }

    private fun scenario(index: Int) = scenarios[index]

    @Test
    fun `priority then FIFO, failures release leases`() = runBlocking<Unit> {
        val s = scenario(0)
        val (p, _) = pool((s["poolSize"] as Number).toInt())
        val order = Collections.synchronizedList(ArrayList<String>())
        val hold = CompletableDeferred<Unit>()
        val submitted = Fixtures.list(s["submitted"]).map { Fixtures.list(it) }
        val first = async { p.run((submitted[0][0] as Number).toInt()) { hold.await() } }
        until { p.busy == 1 }
        val tasks = submitted.drop(1).map { (priority, name) ->
            async { p.run((priority as Number).toInt()) { order += name as String } }.also { delay(10) }
        }
        hold.complete(Unit)
        first.await()
        tasks.awaitAll()
        assertEquals(s["runOrder"], order.toList())
        val message = Fixtures.obj(Fixtures.obj(s["failure"])["error"])["message"]
        val failure = runCatching { p.run(0) { throw IllegalStateException(message as String) } }.exceptionOrNull()
        assertEquals(message, failure?.message)
        delay(10)
        assertEquals((s["busyAfter"] as Number).toInt(), p.busy)
    }

    @Test
    fun `review reservation keeps one slot for interactive work`() = runBlocking<Unit> {
        val s = scenario(1)
        val (p, _) = pool((s["poolSize"] as Number).toInt())
        val hold = CompletableDeferred<Unit>()
        var second = false
        var interactive = false
        val first = async { p.run(1) { hold.await() } }
        val next = async { p.run(1) { second = true } }
        delay(10)
        assertEquals((s["busyWhileHeld"] as Number).toInt(), p.busy)
        assertEquals(s["secondRanEarly"], second)
        p.run(0) { interactive = true }
        assertEquals(s["interactiveRan"], interactive)
        assertEquals(s["secondBeforeRelease"], second)
        hold.complete(Unit)
        first.await()
        next.await()
        assertEquals(s["secondRanAfterRelease"], second)
        assertEquals(0, p.preemptions)
    }

    @Test
    fun `queued cancel never runs and shutdown rejects queued work`() = runBlocking<Unit> {
        val s = scenario(2)
        val (p, _) = pool((s["poolSize"] as Number).toInt())
        val hold = CompletableDeferred<Unit>()
        val first = async { p.run(0) { hold.await() } }
        until { p.busy == 1 }
        var ran = false
        val queued = async { p.run(0) { ran = true } }
        delay(10)
        queued.cancel()
        // Desktop "aborted" is coroutine cancellation here.
        assertEquals(Fixtures.obj(s["aborted"])["code"], codeOf { queued.await() })
        assertEquals(s["abortedTaskRan"], ran)
        val abandoned = task { p.run(0) {} }
        delay(10)
        p.kill()
        // Same code; the message differs on purpose (the desktop one names STOCKFISH_PATH and bun run doctor).
        assertEquals(Fixtures.obj(s["shutdown"])["code"], codeOf { abandoned.await() })
        hold.complete(Unit)
        first.await()
    }

    @Test
    fun `pool waits for stop and bestmove when a task throws mid-search`() = runBlocking<Unit> {
        val s = scenario(3)
        val (p, _) = pool((s["poolSize"] as Number).toInt(), s["mode"] as String)
        val detached = CoroutineScope(Dispatchers.Default)
        try {
            val message = Fixtures.obj(s["failed"])["message"] as String
            val failed = async {
                runCatching {
                    p.run(0) { engine ->
                        detached.launch { runCatching { engine.search(START, Go(depth = 4)) } }
                        until { engine.state == UciState.SEARCHING }
                        throw IllegalStateException(message)
                    }
                }.exceptionOrNull()
            }
            var seen: String? = null
            val next = async { p.run(0) { engine -> seen = engine.state.wire } }
            assertEquals(message, failed.await()?.message)
            next.await()
            assertEquals(s["nextTaskSawState"], seen)
            delay(10)
            assertEquals((s["busyAfter"] as Number).toInt(), p.busy)
        } finally {
            detached.cancel()
        }
    }

    @Test
    fun `argument and lifecycle errors`() = runBlocking<Unit> {
        val s = scenario(4)
        val (p, _) = pool()
        val invalid = Fixtures.obj(Fixtures.obj(s["invalidPriority"])["error"])
        val error = runCatching { p.run(3) {} }.exceptionOrNull() as app.luna.chess.coach.LunaError
        assertEquals(invalid["code"], error.code)
        assertEquals(invalid["message"], error.message)
        assertEquals("bad_request", codeOf { p.run(-1) {} })
        assertEquals(Fixtures.obj(Fixtures.obj(s["preAborted"])["error"])["code"], codeOf { coroutineScope { cancel(); p.run(0) {} } })
        p.kill()
        val closed = Fixtures.obj(Fixtures.obj(s["closed"])["error"])
        val closedError = runCatching { p.run(0) {} }.exceptionOrNull() as app.luna.chess.coach.LunaError
        assertEquals(closed["code"], closedError.code)
        assertEquals(closed["message"], closedError.message)
    }

    /** SPEC-ANDROID 2.3: with one engine a queued interactive job stops a review, which reruns afterwards. */
    @Test
    fun `interactive work preempts a running review within 200 ms`() = runBlocking<Unit> {
        val (p, fakes) = pool(1, "waitstop")
        val engine = fakes.engine
        val attempts = AtomicInteger()
        val review = async {
            p.run(1) { e ->
                attempts.incrementAndGet()
                e.search(START, Go(depth = 4)).bestmove
            }
        }
        until { fakes.count("go depth") == 1 }
        val started = nowMs()
        var waited = -1L
        val result = p.run(0) { e ->
            waited = nowMs() - started
            assertEquals(UciState.IDLE, e.state)
            "interactive"
        }
        assertEquals("interactive", result)
        assertTrue("preemption took $waited ms", waited in 0 until 200)
        assertEquals(1, p.preemptions)
        assertTrue("stop" in fakes.commands())
        // The review is requeued and searches again from the start; stop it to let it finish.
        until { attempts.get() == 2 && fakes.count("go depth") == 2 }
        engine.stop()
        assertEquals("d2d4", review.await())
        assertEquals(2, attempts.get())
        assertEquals(0, p.busy)
    }

    @Test
    fun `interactive work never preempts interactive work or a disabled pool`() = runBlocking<Unit> {
        val (p, _) = pool()
        val hold = CompletableDeferred<Unit>()
        val first = async { p.run(0) { hold.await() } }
        until { p.busy == 1 }
        var ran = false
        val second = async { p.run(0) { ran = true } }
        delay(60)
        assertFalse(ran)
        assertEquals(0, p.preemptions)
        hold.complete(Unit)
        first.await()
        second.await()

        val (q, _) = pool(preempt = false)
        val reviewHold = CompletableDeferred<Unit>()
        val review = async { q.run(1) { reviewHold.await() } }
        until { q.busy == 1 }
        val click = async { q.run(0) { "late" } }
        delay(60)
        assertFalse(click.isCompleted)
        assertEquals(0, q.preemptions)
        reviewHold.complete(Unit)
        review.await()
        assertEquals("late", click.await())
    }

    @Test
    fun `a probe is preempted before a review`() = runBlocking<Unit> {
        val (p, fakes) = pool(2, "waitstop")
        val probe = async { runCatching { p.run(2) { e -> e.search(START, Go(depth = 4)) } } }
        val review = async { runCatching { p.run(1) { e -> e.search(START, Go(depth = 4)) } } }
        until { fakes.count("go depth") == 2 }
        assertEquals("ok", p.run(0) { "ok" })
        assertEquals(1, p.preemptions)
        // The review kept its engine; the probe was requeued and searches again (a third go).
        until { fakes.count("go depth") == 3 }
        assertEquals(1, fakes.count("stop"))
        probe.cancel()
        review.cancel()
        probe.join()
        review.join()
        until { p.busy == 0 }
    }
}
