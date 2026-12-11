package app.luna.chess.engine.analysis

import app.luna.chess.coach.chess.Color
import app.luna.chess.engine.uci.UciScore
import org.junit.Assert.assertEquals
import org.junit.Test

/** Port of the desktop "win probability curve, WDL, mate and side conversion" test (shared/winprob.ts). */
class WinProbTest {
    @Test
    fun `curve, WDL, mate and side conversion`() {
        assertEquals(50.0, WinProb.winPct(UciScore(cp = 0)), 0.0)
        for (cp in listOf(30, 100, 900)) {
            assertEquals(100.0, WinProb.winPct(UciScore(cp = cp)) + WinProb.winPct(UciScore(cp = -cp)), 1e-9)
        }
        assertEquals(100.0, WinProb.winPct(UciScore(cp = 100_000)), 1e-9)
        assertEquals(0.0, WinProb.winPct(UciScore(mate = -2), listOf(1000, 0, 0)), 0.0)
        assertEquals(100.0, WinProb.winPct(UciScore(mate = 1)), 0.0)
        assertEquals(65.0, WinProb.winPct(UciScore(cp = 10), listOf(400, 500, 100)), 0.0)
        val s = Score(40, null, 60.0, listOf(200, 800, 0))
        assertEquals(s, WinProb.forSide(WinProb.forSide(s, Color.BLACK), Color.BLACK))
        assertEquals(Score(-40, null, 40.0, listOf(0, 800, 200)), WinProb.forSide(s, Color.BLACK))
        assertEquals(s, WinProb.forSide(s, Color.WHITE))
    }
}
