package app.luna.chess

import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.luna.ChatMessage
import app.luna.chess.coach.luna.GenerationOptions
import app.luna.chess.core.EngineState
import app.luna.chess.core.LunaState
import app.luna.chess.data.json.Json
import app.luna.chess.engine.analysis.AnalyzeOptions
import app.luna.chess.llm.LlamaClient
import app.luna.chess.services.cloud.CloudEngineAnalysis
import app.luna.chess.services.cloud.CloudLuna
import app.luna.chess.services.cloud.CloudRefusal
import app.luna.chess.services.cloud.CloudServer
import app.luna.chess.services.cloud.CloudStockfish
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The app's side of the cloud, against a local server that sleeps, drops connections and refuses like the real one. */
class CloudTest {
    private class Request(val path: String, val authorization: String?, val body: Map<*, *>) {
        val positions get() = (body["positions"] as List<*>).map { it as String }
    }

    private lateinit var socket: ServerSocket
    private val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())
    /** One per request, in order; the last one stays. */
    private val script = ArrayDeque<(Request, OutputStream) -> Unit>()
    private val url get() = "http://127.0.0.1:${socket.localPort}"

    @Before fun start() {
        socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) { val s = try { socket.accept() } catch (_: IOException) { break }; thread(isDaemon = true) { try { s.use(::serve) } catch (_: IOException) {} } }
        }
    }
    @After fun stop() = socket.close()

    private fun serve(s: Socket) {
        val input = s.getInputStream().bufferedReader()
        val head = generateSequence { input.readLine()?.ifEmpty { null } }.toList()
        fun header(name: String) = head.firstOrNull { it.startsWith("$name:", true) }?.substringAfter(":")?.trim()
        val body = CharArray(header("Content-Length")?.toInt() ?: 0).also { var at = 0; while (at < it.size) at += input.read(it, at, it.size - at) }
        val request = Request(head.first().split(" ")[1], header("Authorization"), Json.parse(String(body).ifEmpty { "{}" }) as Map<*, *>)
        requests += request
        val step = synchronized(script) { if (script.size > 1) script.removeFirst() else script.first() }
        step(request, s.getOutputStream())
    }

    private fun status(code: Int): (Request, OutputStream) -> Unit = { _, out -> out.write("HTTP/1.1 $code X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }
    private fun OutputStream.begin() = write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray())
    private fun OutputStream.line(text: String) { val b = (text + "\n").toByteArray(); write("${b.size.toString(16)}\r\n".toByteArray() + b + "\r\n".toByteArray()); flush() }
    private fun OutputStream.end() = write("0\r\n\r\n".toByteArray())

    /** What the engine server says about one position: its first legal move, at the asked depth. */
    private fun OutputStream.answer(r: Request, i: Int) {
        val move = Position.fromStrictFen(r.positions[i]).legalMoves().first().uci
        val depth = (r.body["depth"] as Number).toInt()
        for (d in listOf(6, depth)) line("""{"i":$i,"info":"info depth $d multipv 1 score cp ${i * 10} wdl 400 500 100 nodes 5 nps 1000 time 1 pv $move"}""")
        line("""{"i":$i,"done":"Stockfish test"}""")
    }
    private val answers: (Request, OutputStream) -> Unit = { r, out -> out.begin(); out.line("{}"); r.positions.indices.reversed().forEach { out.answer(r, it) }; out.end() }

    private fun server() = CloudServer(url, "key.secret", Dispatchers.IO, pollMillis = 5)
    private fun stockfish() = CloudStockfish(server(), retryMillis = 1)
    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(20_000) { body() } }
    private val exact = AnalyzeOptions(depth = 21, multipv = 1, exact = true)

    /** Fool's mate: four positions to search and the mate itself. */
    private val game = listOf("f2f3", "e7e5", "g2g4", "d8h4").runningFold(Position.fromStrictFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")) { p, m -> p.play(m) }.map { it.fen() }

    @Test fun aGameWaitsForTheServerToWakeAndComesBackInOrder() = test {
        script += listOf(status(503), status(503), answers)
        val results = stockfish().analyzeAll(game, exact).toList()
        assertEquals(game, results.map { it.fen })
        assertEquals("checkmate", results.last().terminal)
        assertTrue(results.dropLast(1).all { it.depth == 21 && it.engine == "Stockfish test" && it.lines.size == 1 })
        assertEquals(3, requests.size)
        requests.last().let {
            assertEquals("Bearer key.secret", it.authorization); assertEquals("/search", it.path)
            assertEquals("the finished game is not sent", game.dropLast(1), it.positions)
            assertEquals(21, (it.body["depth"] as Number).toInt()); assertEquals(false, it.body["live"])
        }
    }

    @Test fun aLostConnectionAsksOnlyForWhatIsMissing() = test {
        script += listOf({ r, out -> out.begin(); out.answer(r, 0); out.answer(r, 1) }, answers)
        assertEquals(game, stockfish().analyzeAll(game, exact).toList().map { it.fen })
        assertEquals(listOf(game.dropLast(1), game.subList(2, 4)), requests.map { it.positions })
    }

    @Test fun aServerThatKeepsFailingIsReported() {
        script += { _, out -> out.begin() }
        val e = assertThrows(IOException::class.java) { test { stockfish().analyze(game[0], exact) } }
        assertTrue(e.message!!, e.message!!.contains("connection")); assertEquals(4, requests.size)
    }

    @Test fun aRefusedTokenIsNotTriedAgain() {
        script += status(401)
        assertThrows(CloudRefusal::class.java) { test { stockfish().analyze(game[0], exact) } }
        assertEquals(1, requests.size)
    }

    @Test fun everyAnalysisIsARequestAtThePlayersDepth() = test {
        script += answers
        val engine = CloudEngineAnalysis(stockfish(), Dispatchers.IO)
        repeat(2) {
            val updates = engine.analyze(game[0], 23, 1).toList()
            assertEquals(listOf(6, 23, 23), updates.map { it.depth }); assertTrue(updates.last().final)
        }
        assertEquals(2, requests.size)
        assertTrue(requests.all { (it.body["depth"] as Number).toInt() == 23 && it.body["live"] == true })
        assertEquals(EngineState.READY, engine.status.value.state)
    }

    @Test fun offlineShowsUntilASearchWorksAgain() = test {
        script += status(403)
        val engine = CloudEngineAnalysis(stockfish(), Dispatchers.IO)
        runCatching { engine.analyze(game[0], 12, 1).last() }
        assertEquals(EngineState.OFFLINE, engine.status.value.state); assertTrue(engine.status.value.error!!.isNotEmpty())
        script.clear(); script += answers
        engine.analyze(game[0], 12, 1).last()
        assertEquals(EngineState.READY, engine.status.value.state)
    }

    @Test fun leavingAPositionClosesItsConnection() = test {
        val closed = CountDownLatch(1)
        script += { r, out -> out.begin(); out.answer(r, 0).also { }; try { while (true) { out.line("{}"); Thread.sleep(5) } } catch (_: IOException) { closed.countDown() } }
        val engine = CloudEngineAnalysis(stockfish(), Dispatchers.IO)
        kotlinx.coroutines.coroutineScope {
            val job = launch(Dispatchers.Default) { engine.analyze(game[0], 12, 1).collect {} }
            engine.status.first { it.depth == 12 }
            job.cancelAndJoin()
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS)); assertEquals(EngineState.READY, engine.status.value.state)
    }

    @Test fun lunaIsWokenWhenItFellAsleep() = test {
        val chat: (Request, OutputStream) -> Unit = { r, out ->
            out.begin()
            if (r.path.startsWith("/v1")) { out.line("data: " + """{"choices":[{"finish_reason":"stop","delta":{"content":"Hello"}}]}"""); out.line("data: [DONE]") }
            out.end()
        }
        script += listOf(status(503), status(503), chat)
        val luna = CloudLuna(server(), LlamaClient(url, "key.secret"), "Luna")
        assertEquals("Hello", luna.chat(listOf(ChatMessage("user", "Hi")), GenerationOptions(10, 0.3)).content)
        assertEquals(listOf("/v1/chat/completions", "/health", "/health", "/v1/chat/completions"), requests.map { it.path })
        assertEquals(LunaState.READY, luna.status.value.state); assertTrue(luna.ready)
    }
}
