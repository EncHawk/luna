package app.luna.chess.engine.uci

import app.luna.chess.coach.chess.Position
import app.luna.chess.engine.TransportClosedException
import app.luna.chess.engine.UciTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections

/**
 * Kotlin port of the *behaviour* of the desktop's scripted engine (tests/fixtures/fake-uci.ts): never real
 * Stockfish, never real strength. Modes: normal, waitstop, timeout, crash, crash-once, restart-fail,
 * handshakehang, readyhang, freshhang, exit-start, analysis, analysis-hang, analysis-mate, analysis-bounds,
 * analysis-illegal, analysis-demo, evidence, evidence-hang, evidence-socratic.
 *
 * [log] records every command received (the desktop fixture's command log). [marker] stands for the
 * desktop marker file and must be shared between respawned fakes for crash-once and restart-fail.
 */
class FakeUciTransport(
    private val mode: String = "normal",
    val log: MutableList<String> = Collections.synchronizedList(ArrayList()),
    private val marker: Marker = Marker(),
    /** Delay before `readyok` (desktop: 5 ms); longer values open a window to cancel during readiness. */
    private val readyDelayMs: Long = 5,
) : UciTransport {
    class Marker {
        @Volatile var set = false
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val inbox = Channel<String>(Channel.UNLIMITED)
    private val out = Channel<String>(Channel.UNLIMITED)
    private val exit = CompletableDeferred<Int>()

    private var currentFen = ""
    private var searches = 0
    private var readyCount = 0
    private var multipv = 3
    private var black = false
    private val timers = ArrayList<Job>()
    private var pending: Job? = null

    override val lines: Flow<String> = out.receiveAsFlow()
    override val isAlive: Boolean get() = !exit.isCompleted

    init {
        scope.launch { for (line in inbox) command(line.trim()) }
    }

    override fun send(line: String) {
        if (exit.isCompleted) throw TransportClosedException("fake engine exited")
        inbox.trySend(line)
    }

    override suspend fun awaitExit(): Int = exit.await()

    override fun kill() = exitWith(137)

    override fun close() {
        if (exit.isCompleted) return
        runCatching { send("quit") }
        runBlocking { withTimeoutOrNull(1_000) { exit.await() } }
        kill()
    }

    private fun output(line: String) {
        if (!exit.isCompleted) out.trySend(line)
    }

    private fun exitWith(code: Int) {
        if (!exit.complete(code)) return
        out.close()
        inbox.close()
        scope.cancel()
    }

    private fun later(ms: Long, body: () -> Unit): Job = scope.launch {
        delay(ms)
        body()
    }

    private fun command(line: String) {
        log += line
        when {
            line == "uci" -> {
                if (mode == "handshakehang" || (mode == "restart-fail" && marker.set)) return
                if (mode == "exit-start") return exitWith(3)
                // The desktop fake writes "id na" first and the rest 2 ms later; a line reader sees one line.
                later(2) {
                    output("id name Fake Stockfish 17.1")
                    output("id author test fixture")
                    for (name in listOf("Threads", "Hash", "UCI_ShowWDL", "MultiPV")) {
                        output("option name $name type spin default 1 min 1 max 128")
                    }
                    output("uciok")
                }
            }
            line == "isready" -> {
                readyCount++
                if (mode != "readyhang" && !(mode == "freshhang" && readyCount > 1)) later(readyDelayMs) { output("readyok") }
            }
            line.startsWith("setoption name MultiPV value ") -> multipv = line.substringAfterLast(' ').toInt()
            line.startsWith("position fen ") -> {
                black = line.split(" ")[3] == "b"
                currentFen = line.removePrefix("position fen ")
            }
            line.startsWith("go ") && mode.startsWith("evidence") -> evidenceGo(line)
            line.startsWith("go ") && mode.startsWith("analysis") -> analysisGo(line)
            line.startsWith("go ") -> {
                searches++
                if (mode == "crash" || ((mode == "crash-once" || mode == "restart-fail") && !marker.set)) {
                    marker.set = true
                    return exitWith(3)
                }
                output("info depth 4 seldepth 5 multipv 1 score cp 34 wdl 411 520 69 nodes 10 nps 100 time 1 pv e2e4 e7e5")
                if (mode !in setOf("waitstop", "timeout", "freshhang")) {
                    pending = later(15) { output("bestmove ${if (searches == 1) "e2e4" else "d2d4"} ponder e7e5") }
                }
            }
            line == "stop" && mode != "timeout" -> {
                pending?.cancel()
                timers.forEach { it.cancel() }
                timers.clear()
                pending = later(30) { output("bestmove ${if (searches == 1) "e2e4" else "d2d4"}") }
            }
            line == "quit" -> exitWith(0)
        }
    }

    private fun ordered(p: Position) = p.legalMoves().sortedWith(
        compareBy({ if ("mate" in it.flags) 0 else 1 }, { if ("capture" in it.flags) 0 else 1 }, { it.uci }),
    )

    private fun evidenceGo(line: String) {
        val position = Position.fromStrictFen(currentFen)
        val moves = ordered(position).take(multipv)
        val depth = if ("depth" in line) line.substringAfterLast(' ').toInt() else 8
        for ((i, move) in moves.withIndex()) {
            var p = position.play(move.uci)
            val pv = mutableListOf(move.uci)
            for (ply in 1 until 3) {
                val next = ordered(p).firstOrNull() ?: break
                pv += next.uci
                p = p.play(next.uci)
            }
            val wdl = if (mode == "evidence-socratic") {
                listOf("400 500 100", "380 500 120", "379 500 121", "350 500 150", "300 500 200")[i]
            } else {
                "400 500 100"
            }
            output("info depth $depth multipv ${i + 1} score cp ${30 - i * 10} wdl $wdl pv ${pv.joinToString(" ")}")
        }
        if (mode != "evidence-hang") pending = later(5) { output("bestmove ${moves.firstOrNull()?.uci ?: "(none)"}") }
    }

    private fun analysisGo(line: String) {
        val pvs = if (black) {
            listOf("e7e5 g1f3 b8c6", "c7c5 g1f3 d7d6", "e7e6 d2d4 d7d5", "d7d5 e4d5 d8d5", "g8f6 e4e5 f6d5")
        } else {
            listOf("e2e4 e7e5 g1f3", "d2d4 d7d5 c2c4", "g1f3 d7d5 d2d4", "c2c4 e7e5 b1c3", "b1c3 d7d5 d2d4")
        }
        val target = if ("depth" in line) line.substringAfterLast(' ').toInt() else 8
        val depths = if (target < 6) listOf(target) else (6..target).toList()
        val step = if (mode == "analysis-demo") 110L else 2L
        for ((index, depth) in depths.withIndex()) {
            timers += later(index * step) {
                for (rank in 1..multipv) {
                    val pv = if (mode == "analysis-illegal") "e2e5" else pvs[rank - 1]
                    val score = if (mode == "analysis-mate") "mate -3" else "cp ${40 - rank * 10}"
                    output("info depth $depth multipv $rank score $score wdl 400 500 100 nodes ${depth * 100} nps 12345 time ${index * 110} pv $pv")
                }
                if (mode == "analysis-bounds") output("info depth ${depth + 1} multipv 1 score cp 999 lowerbound pv ${pvs[0]}")
            }
        }
        if (mode != "analysis-hang") {
            timers += later(depths.size * step + 5) { output("bestmove ${if (black) "e7e5" else "e2e4"}") }
        }
    }
}
