package app.luna.chess

import app.luna.chess.core.GameSource
import app.luna.chess.core.SoundSet
import app.luna.chess.core.model.Side
import app.luna.chess.integration.CoachChessGame
import app.luna.chess.services.OnlineGames
import app.luna.chess.ui.board.BoardSound
import app.luna.chess.ui.board.SoundSynth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OnlineGamesTest {
    private val urls = ArrayList<String>()
    private fun games(body: String) = OnlineGames(Dispatchers.Unconfined) { url, _ -> urls += url; body }
    private val pgn = "[Site \"https://lichess.org/abcdEFGH\"]\n[White \"Anna\"]\n[Black \"Bea\"]\n[Result \"*\"]\n\n1. e4 e5 *\n"

    @Test fun lichessUserAndGameLinks() = runBlocking<Unit> {
        val byUser = games(pgn).lichess("bea", 5, null).single()
        assertEquals("https://lichess.org/api/games/user/bea?max=5", urls.last())
        assertEquals(GameSource.LICHESS, byUser.source); assertEquals("abcdEFGH", byUser.sourceId)
        assertEquals("the side is found from the name", Side.BLACK, byUser.side)
        games(pgn).lichess("bea", 5, Side.WHITE); assertTrue(urls.last().endsWith("&color=white"))
        val byLink = games(pgn).lichess("https://lichess.org/abcdEFGHijkl/black#12", 5, null).single()
        assertEquals("https://lichess.org/game/export/abcdEFGH", urls.last()); assertNull(byLink.side)
        assertTrue(games("").lichess("bea", 5, null).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { games(pgn).lichess("no spaces here", 5, null) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { games(pgn).lichess("https://evil.example/lichess.org/abcdEFGH", 5, null) } }
    }

    @Test fun chessComMonth() = runBlocking<Unit> {
        val body = """{"games":[{"url":"https://www.chess.com/game/live/1","pgn":"[White \"Anna\"]\n[Black \"Bea\"]\n\n1. d4 d5 *","white":{"username":"Anna"},"black":{"username":"Bea"}}]}"""
        val game = games(body).chessCom("ANNA", 2026, 3, null).single()
        assertEquals("https://api.chess.com/pub/player/ANNA/games/2026/03", urls.last())
        assertEquals(Side.WHITE, game.side); assertEquals("https://www.chess.com/game/live/1", game.sourceId)
        assertThrows(java.io.IOException::class.java) { runBlocking { games("<html>").chessCom("anna", 2026, 3, null) } }
    }
}

class SoundTest {
    @Test fun everySoundIsAudibleAndFades() {
        for (set in SoundSet.entries) for (sound in BoardSound.entries) {
            val pcm = SoundSynth.render(set, sound)
            assertTrue("$set $sound", pcm.maxOf { abs(it.toInt()) } in 1_500..30_000)
            assertTrue("$set $sound ends quietly", pcm.takeLast(200).all { abs(it.toInt()) < 200 })
            assertTrue(pcm.size < SoundSynth.RATE)
        }
    }

    @Test fun theMoveDecidesTheSound() {
        val chess = CoachChessGame()
        fun sound(fen: String, uci: String): BoardSound? {
            val before = chess.view(fen); val after = chess.play(fen, uci)!!
            return SoundSynth.soundFor(before, after, after.lastMove!!.from, after.lastMove!!.to)
        }
        assertEquals(BoardSound.MOVE, sound(chess.startFen, "e2e4"))
        assertEquals(BoardSound.CAPTURE, sound("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1", "e4d5"))
        assertEquals("en passant", BoardSound.CAPTURE, sound("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1", "e5d6"))
        assertEquals(BoardSound.CASTLE, sound("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1", "e1c1"))
        assertEquals(BoardSound.CHECK, sound("4k3/8/8/8/8/8/8/R3K3 w - - 0 1", "a1a8"))
        assertEquals(BoardSound.PROMOTE, sound("8/P7/8/4k3/8/8/8/4K3 w - - 0 1", "a7a8n"))
        assertEquals(BoardSound.MATE, sound("6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1", "d1d8"))
        val after = chess.play(chess.startFen, "e2e4")!!
        assertNull("stepping back is silent", SoundSynth.soundFor(after, chess.view(chess.startFen), 12, 28))
    }
}
