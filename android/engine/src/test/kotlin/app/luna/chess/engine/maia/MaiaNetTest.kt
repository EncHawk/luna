package app.luna.chess.engine.maia

import app.luna.chess.coach.chess.Position
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class MaiaNetTest {
    private val dir = File(System.getProperty("luna.maiaDir") ?: "../../models/maia")
    private fun file(rating: Int) = File(dir, "maia-$rating.pb.gz").also { assumeTrue("Maia networks are not installed", it.isFile) }

    /** The game's positions, oldest first, as the app passes them. */
    private fun game(start: String, moves: List<String>): List<String> {
        val first = if (start == "startpos") Position.start() else Position.fromStrictFen(start)
        return moves.runningFold(first) { p, m -> p.play(p.legalMoves().first { it.uci == m || MaiaNet.lc0Uci(it) == m }.uci) }.map { it.fen() }
    }

    @Test fun `policies equal lc0's`() {
        val nets = HashMap<Int, MaiaNet>()
        val cases = javaClass.getResource("/maia-lc0.txt")!!.readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }
        assertTrue(cases.size > 100)
        var worst = 0f
        for (line in cases) {
            val (rating, start, moves, policy) = line.split('|')
            val expected = policy.split(' ').chunked(2).associate { (m, p) -> m to p.toFloat() }
            val fens = game(start, moves.split(' ').filter { it.isNotEmpty() })
            val names = Position.fromStrictFen(fens.last()).legalMoves().associate { it.uci to MaiaNet.lc0Uci(it) }
            val got = nets.getOrPut(rating.toInt()) { MaiaNet.load(file(rating.toInt()).inputStream()) }
                .policy(fens).associate { (m, p) -> names.getValue(m) to p * 100 }
            assertEquals(line.take(120), expected.keys, got.keys)
            for ((m, p) in expected) {
                worst = maxOf(worst, kotlin.math.abs(p - got.getValue(m)))
                assertEquals("$m in ${line.take(120)}", p, got.getValue(m), 0.25f)
            }
        }
        println("Maia: ${cases.size} positions, largest difference from lc0 $worst percentage points")
    }

    @Test fun `opening moves vary and later ones do not`() {
        val policy = listOf("e2e4" to .6f, "d2d4" to .3f, "a2a3" to .01f)
        val opening = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        val random = Random(1)
        assertEquals(setOf("e2e4", "d2d4"), (1..200).map { MaiaPlayer.choose(policy, opening, random) }.toSet())
        assertEquals(setOf("e2e4"), (1..200).map { MaiaPlayer.choose(policy, opening.dropLast(1) + "20", random) }.toSet())
    }

    @Test fun `plays a legal move and none when the game is over`() = runTest {
        val maia = MaiaPlayer { file(it).inputStream() }
        val started = System.nanoTime()
        val fens = game("startpos", listOf("e2e4", "e7e5", "g1f3"))
        assertTrue(maia.move(fens, 1900) in Position.fromStrictFen(fens.last()).legalMoves().map { it.uci })
        println("Maia: first move ${(System.nanoTime() - started) / 1_000_000} ms with loading")
        repeat(20) { maia.move(fens, 1900) }
        val warm = System.nanoTime()
        repeat(10) { maia.move(fens, 1900) }
        println("Maia: ${(System.nanoTime() - warm) / 10_000_000} ms per move")
        assertNull(maia.move(listOf("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1"), 1900))
    }
}
