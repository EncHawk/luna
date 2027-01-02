package app.luna.chess.coach.training

import app.luna.chess.coach.analysis.AnalysisResult
import app.luna.chess.coach.analysis.Line
import app.luna.chess.coach.analysis.Score
import app.luna.chess.coach.chess.Position
import app.luna.chess.coach.analysis.ProbeResult
import app.luna.chess.coach.luna.LunaWhy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveIdeasTest {
    private fun analysis(fen: String, vararg sans: String, mate: Int? = null): Pair<Position, AnalysisResult> {
        val position = Position.fromStrictFen(fen)
        val lines = sans.mapIndexed { i, san ->
            val move = position.legalMoves().first { it.san.trimEnd('+', '#') == san }
            Line(i + 1, move, Score(if (mate == null) 30 else null, mate, 53.0), 14, listOf(move.uci), listOf(move.san))
        }
        return position to AnalysisResult(position.fen(), 14, 3, "test", null, null, lines.first().score, lines)
    }

    private fun ideas(fen: String, vararg sans: String, mate: Int? = null) = analysis(fen, *sans, mate = mate).let { (p, a) -> MoveIdeas(p, a) }

    private fun says(fen: String, san: String, hint: String, does: String) {
        val ideas = ideas(fen, san)
        assertTrue("$san: ${ideas.first().text}", hint in ideas.first().text)
        assertTrue("$san: ${ideas.reason()}", does in ideas.reason())
        assertFalse("the first hint never names the move: ${ideas.first().text}", ideas.best.san in ideas.first().text)
    }

    @Test fun theFirstHintIsAboutThisPosition() {
        says("rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2", "Nf3", "knight on g1 is still at home", "gets your knight into the game")
        says("r3k3/8/8/3N4/8/8/8/4K3 w - - 0 30", "Nc7", "fork", "forks the king and a rook")
        says("4k3/8/2n5/8/8/8/8/2R1K3 w - - 0 30", "Rxc6", "knight on c6 can be taken", "takes the knight on c6")
        says("r1bqkbnr/pppp1ppp/2n5/4p2Q/2B1P3/8/PPPP1PPP/RNB1K1NR b KQkq - 3 3", "g6", "threatens checkmate on f7", "stops checkmate on f7")
        says("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 30", "Rd8", "checkmate in one", "is checkmate")
        says("r1bqk1nr/pppp1ppp/2n5/2b1p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4", "O-O", "king is still in the middle", "gets your king safe")
        says("4k3/8/2n5/8/8/8/8/4KB2 w - - 0 30", "Bb5", "pin a knight to the king", "pins the knight to the king")
        says("4k3/8/8/8/4P3/8/8/4K3 w - - 0 40", "e5", "No enemy pawn can stop your pawn on e4", "pushes your passed pawn")
        says("4k3/8/8/8/8/3p4/4N3/4K3 w - - 0 40", "Nc3", "knight on e2 is in danger", "takes your knight out of danger")
        says("r3kb1r/ppp2ppp/2n1bn2/3pp3/8/2P1P3/PP1PBPPP/RNBQ1RK1 w kq - 0 8", "h3", "king is short of squares", "gives your king an escape square")
        says("rnbqkbnr/ppp1pppp/8/3p4/2PP4/8/PP2PPPP/RNBQKBNR b KQkq - 0 2", "e6", "bishop on f8 is shut in", "opens a diagonal for your bishop")
    }

    @Test fun nothingIsSaidTwice() {
        assertEquals("Rd8# is checkmate.", ideas("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 30", "Rd8").reason())
        assertEquals("Nxd7 takes the bishop that gives check and keeps your queen on e6 safe.", ideas("4kb1r/p2B1ppp/4qn2/4p1B1/4P3/1Q6/PPP2PPP/2KR4 b k - 0 15", "Nxd7").reason())
    }

    @Test fun aQuietMoveAnswersAThreat() {
        val fen = "4k3/8/8/8/3n4/8/8/R3K3 w - - 0 30"
        val (p, a) = analysis(fen, "Ra2")
        assertFalse(MoveIdeas(p, a).speaks)
        val theirs = Position.fromStrictFen(fen.replace(" w ", " b "))
        val fork = theirs.legalMoves().first { it.san == "Nc2+" }
        fun threat(swing: Double) = MoveIdeas(p, a, ProbeResult("before", fen = theirs.fen(), threatMove = fork, pvSan = listOf(fork.san), pvUci = listOf(fork.uci), swingPct = swing, real = true))
        assertEquals("Your opponent would like to play Nc2+. Do something about it.", threat(40.0).first().text)
        assertEquals("Ra2 answers the threat of Nc2+.", threat(40.0).reason())
        assertFalse("a move that costs nothing is no threat", threat(3.0).speaks)
    }

    @Test fun lunasSentenceSaysOnlyWhatIsKnown() {
        val does = listOf("gets your knight into the game", "attacks the pawn on e5")
        fun said(reply: String) = LunaWhy.sentence(reply, "Nf3", does)
        assertEquals("Nf3 develops your knight and attacks e5 at once.", said("Nf3 develops your knight and attacks e5 at once. It also helps you castle."))
        assertNull("cut off", said("Nf3 develops your knight and"))
        assertNull("too long", said("Nf3 " + "gets going and ".repeat(9) + "more."))
        assertNull("another move", said("Nf3 attacks e5 and prepares Bc4."))
        assertNull("another square", said("Nf3 attacks the pawn on d4."))
        for (claim in listOf("pins the knight", "wins a pawn", "forks two pieces", "stops the threat", "trades knights")) assertNull(claim, said("Nf3 $claim."))
        assertNull("her instructions", LunaWhy.sentence("It trades pawns, which is what the facts say.", "dxc4", listOf("trades pawns")))
        val queen = listOf("takes the queen that gives check")
        assertNull("no check", LunaWhy.sentence("Rxc5 takes the queen with check.", "Rxc5", queen))
        assertEquals("Rxc5+ takes the queen with check.", LunaWhy.sentence("Rxc5+ takes the queen with check.", "Rxc5+", queen))
        assertEquals("cxd5 trades pawns.", LunaWhy.sentence("Cxd5 trades pawns.", "cxd5", listOf("trades pawns")))
    }
}
