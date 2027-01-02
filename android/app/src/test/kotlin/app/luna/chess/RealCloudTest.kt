package app.luna.chess

import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaMessage
import app.luna.chess.core.LunaRequest
import app.luna.chess.llm.LlamaClient
import app.luna.chess.services.EngineSearches
import app.luna.chess.services.LocalLunaCoach
import app.luna.chess.services.LocalPlayHelp
import app.luna.chess.services.cloud.CloudEngineAnalysis
import app.luna.chess.services.cloud.CloudLuna
import app.luna.chess.services.cloud.CloudServer
import app.luna.chess.services.cloud.CloudStockfish
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Opt-in: the app's own code against the deployed cloud, with the settings in local.properties. Uses credits: -Pluna.testCloud */
class RealCloudTest {
    private val config = Triple(BuildConfig.CLOUD_ENGINE_URL, BuildConfig.CLOUD_LUNA_URL, BuildConfig.CLOUD_TOKEN)
    private val io = Dispatchers.IO
    private val stockfish by lazy { CloudStockfish(CloudServer(config.first, config.third, io)) }
    private val began = System.nanoTime()
    private fun say(text: String) = println("%6.1fs %s".format((System.nanoTime() - began) / 1e9, text))

    @Before fun optIn() = assumeTrue("set -Pluna.testCloud", System.getProperty("luna.testCloud") != null)

    @Test fun aWholeGameIsReviewed() = runBlocking {
        val game = Pgn.parsePgnText(OPERA + "\n" ).single()
        val fens = listOf(game.initialFen) + game.plies.map { it.fenAfter }
        val searches = EngineSearches({ stockfish }, io)
        var before = emptyList<Any>()
        for (depth in listOf(20, 20, 22)) {
            val t = System.nanoTime()
            val results = searches.game(fens, depth, 3).toList()
            assertEquals(fens.size, results.size); assertEquals("checkmate", results.last().terminal)
            assertTrue(results.dropLast(1).all { it.depth >= depth })
            // The second time the cloud answers from its saved searches, with the same result.
            val lines = results.map { it.lines }
            if (depth == 20 && before.isNotEmpty()) assertEquals(before, lines)
            before = lines
            say("review of ${fens.size} positions at depth $depth: %.1fs".format((System.nanoTime() - t) / 1e9))
        }
    }

    @Test fun theBoardIsAnalysedLive() = runBlocking {
        val engine = CloudEngineAnalysis(stockfish, io)
        for (depth in listOf(18, 22)) {
            val t = System.nanoTime()
            val updates = engine.analyze(MIDDLEGAME, depth, 3).toList()
            assertTrue(updates.last().final && updates.last().depth >= depth && updates.last().lines.size == 3)
            say("live depth $depth: ${updates.size} updates, %.1fs, ${updates.last().nps / 1000} kn/s, ${updates.last().lines.first().pvSan.take(4)}".format((System.nanoTime() - t) / 1e9))
        }
        say("threat: ${engine.threat(MIDDLEGAME).summary}")
    }

    @Test fun lunaAnswersAndFollowsUp() = runBlocking {
        val runtime = CloudLuna(CloudServer(config.second, config.third, io), LlamaClient(config.second, config.third, 15_000), "Luna")
        val coach = LocalLunaCoach(EngineSearches({ stockfish }, io), runtime, runtime.status, {}, io, wakeEarly = true)
        suspend fun ask(vararg history: LunaMessage): String {
            val t = System.nanoTime(); var first = 0L; var tokens = 0
            var done: LunaEvent.Done? = null
            coach.talk(LunaRequest(MIDDLEGAME, history = history.toList())).collect { e ->
                when (e) {
                    is LunaEvent.Token -> { if (first == 0L) first = System.nanoTime(); tokens++ }
                    is LunaEvent.Done -> done = e
                    is LunaEvent.Status -> say(e.message)
                    is LunaEvent.Tool -> say("tool ${e.use}")
                    else -> Unit
                }
            }
            say("first word after %.1fs, all after %.1fs, $tokens tokens, check ${done!!.check}, ${done!!.links.size} moves\n${done!!.text}".format((first - t) / 1e9, (System.nanoTime() - t) / 1e9))
            assertTrue(done!!.text.length > 40)
            return done!!.text
        }
        val insight = ask()
        ask(LunaMessage(false, insight), LunaMessage(true, "What about Ng5?"))
        Unit
    }

    @Test fun hintsAndLunasReasonsInAGame() = runBlocking {
        val runtime = CloudLuna(CloudServer(config.second, config.third, io), LlamaClient(config.second, config.third, 15_000), "Luna")
        val help = LocalPlayHelp(EngineSearches({ stockfish }, io), runtime, MutableStateFlow(true), io)
        val times = ArrayList<Double>(); var silent = 0
        runtime.ensureReady(); say("Luna is awake")
        for (pgn in listOf(OPERA, PLAIN)) Pgn.parsePgnText(pgn + "\n").single().let { g -> listOf(g.initialFen) + g.plies.map { it.fenAfter } }.dropLast(1).forEachIndexed { i, fen ->
            val move = help.bestMove(fen)
            val t = System.nanoTime(); val why = if (i % 3 == 0) help.why(fen) else "-"
            if (i % 3 == 0) { times += (System.nanoTime() - t) / 1e9; if (why == null) silent++ }
            println("${fen.substringBefore(" -")}\n   1 ${help.hint(fen, 1).text}\n   2 ${help.hint(fen, 2).text}\n   = ${move.reason}\n   L $why")
        }
        say("Luna: median %.1fs, slowest %.1fs, nothing to say $silent of ${times.size}".format(times.sorted()[times.size / 2], times.max()))
        assertTrue(silent < times.size / 2)
    }

    private companion object {
        const val PLAIN = "1. d4 d5 2. c4 e6 3. Nc3 Nf6 4. Bg5 Be7 5. e3 O-O 6. Nf3 Nbd7 7. Rc1 c6 8. Bd3 dxc4 9. Bxc4 Nd5 10. Bxe7 Qxe7 11. O-O Nxc3 12. Rxc3 e5 13. dxe5 Nxe5 14. Nxe5 Qxe5 15. f4 Qe4 16. Bb3 Bf5 17. Qh5 g6 18. Qh6 Rad8 19. Bc2 Qd5 20. Bxf5 Qxf5 21. e4 Qc5+ 22. Kh1 Rd4 23. Rh3 Qh5 24. Rxh5 gxh5 25. Qxh5 *"
        const val MIDDLEGAME = "r1bqk2r/pppp1ppp/2n2n2/2b1p3/2B1P3/2N2N2/PPPP1PPP/R1BQK2R w KQkq - 6 5"
        const val OPERA = "1. e4 e5 2. Nf3 d6 3. d4 Bg4 4. dxe5 Bxf3 5. Qxf3 dxe5 6. Bc4 Nf6 7. Qb3 Qe7 8. Nc3 c6 9. Bg5 b5 10. Nxb5 cxb5 11. Bxb5+ Nbd7 12. O-O-O Rd8 13. Rxd7 Rxd7 14. Rd1 Qe6 15. Bxd7+ Nxd7 16. Qb8+ Nxb8 17. Rd8# 1-0"
    }
}
