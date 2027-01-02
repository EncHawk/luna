package app.luna.chess.services

import app.luna.chess.coach.pgn.ParsedGame
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.core.GameSource
import app.luna.chess.core.model.Side
import app.luna.chess.data.json.Json
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder

/** A site refused; [retryAfterMillis] is how long it asked callers to stay away. */
class SiteException(val code: Int, message: String, val retryAfterMillis: Long? = null) : IOException(message)

/** Public games from Lichess and chess.com (port of server/importers). One request at a time, as both sites ask. */
class OnlineGames(private val io: CoroutineDispatcher, private val fetch: (url: String, accept: String) -> String = ::httpText) {
    private val serial = Mutex()

    internal suspend fun text(url: String, accept: String): String = serial.withLock { runInterruptible(io) { fetch(url, accept) } }

    suspend fun lichess(usernameOrUrl: String, max: Int, side: Side?): List<Imported> {
        val id = gameId(usernameOrUrl)
        if (id != null) {
            val game = Pgn.parsePgnText(text("https://lichess.org/game/export/$id", PGN)).singleOrNull() ?: throw IOException("Expected one Lichess game")
            return listOf(Imported(game, GameSource.LICHESS, sourceId(game), side))
        }
        require(USERNAME.matches(usernameOrUrl)) { "Enter a public username or a Lichess game URL" }
        val color = when (side) { Side.WHITE -> "&color=white"; Side.BLACK -> "&color=black"; null -> "" }
        val pgn = text("https://lichess.org/api/games/user/${encode(usernameOrUrl)}?max=${max.coerceIn(1, 50)}$color", PGN)
        if (pgn.isBlank()) return emptyList()
        return Pgn.parsePgnText(pgn).map { Imported(it, GameSource.LICHESS, sourceId(it), side ?: detectSide(it.white, it.black, usernameOrUrl)) }
    }

    suspend fun chessCom(username: String, year: Int, month: Int, side: Side?): List<Imported> {
        require(USERNAME.matches(username)) { "Enter a public chess.com username" }
        val body = text("https://api.chess.com/pub/player/${encode(username)}/games/$year/${"%02d".format(month)}", "application/json")
        val games = try { Json.parse(body).asObject()["games"].asList().map { it.asObject() } } catch (_: RuntimeException) { throw IOException("chess.com sent an answer Luna cannot read") }
        if (games.size > 50) throw IOException("That month has more than 50 games; download its PGN and import a part of it")
        return games.map { g ->
            val game = Pgn.parsePgnText(g["pgn"] as? String ?: throw IOException("chess.com sent a game without moves")).single()
            val name = { key: String -> g[key].asObject()["username"] as String }
            Imported(game, GameSource.CHESSCOM, g["url"] as String, side ?: detectSide(name("white"), name("black"), username))
        }
    }

    internal companion object {
        const val PGN = "application/x-chess-pgn"
        /** A month of blitz on chess.com is several MB. */
        private const val MAX_BYTES = 16 * 1024 * 1024
        private const val PAUSE_MILLIS = 60_000L
        val USERNAME = Regex("[A-Za-z0-9_-]{1,50}")
        private val GAME_PATH = Regex("^/([a-zA-Z0-9]{8})(?:[a-zA-Z0-9]{4})?(?:/(?:white|black))?/?$")

        fun encode(s: String) = URLEncoder.encode(s, "UTF-8")

        /** The id in a Lichess game link (with or without https://), or null for anything else. */
        fun gameId(input: String): String? {
            if ("lichess.org/" !in input) return null
            val uri = runCatching { URI(if ("://" in input) input else "https://$input") }.getOrNull()
            return uri?.takeIf { it.host == "lichess.org" }?.path?.let { GAME_PATH.find(it)?.groupValues?.get(1) }
                ?: throw IllegalArgumentException("That is not a Lichess game link")
        }

        fun sourceId(game: ParsedGame): String = runCatching { game.headers["Site"]?.let(::gameId) }.getOrNull() ?: Pgn.dedupeKey(game)

        fun detectSide(white: String, black: String, username: String): Side? =
            if (white.equals(username, true)) Side.WHITE else if (black.equals(username, true)) Side.BLACK else null

        fun httpText(url: String, accept: String): String {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000; c.readTimeout = 30_000; c.instanceFollowRedirects = false
                c.setRequestProperty("Accept", accept)
                c.setRequestProperty("User-Agent", "TalkingStockfish/0.1 (+https://github.com/EncHawk/luna)")
                when (val code = c.responseCode) {
                    200 -> Unit
                    404 -> throw SiteException(code, "No public games found for that name")
                    429 -> throw SiteException(code, "The site asks to slow down. Try again in a minute.", retryAfter(c))
                    else -> throw SiteException(code, "The site answered with an error ($code)")
                }
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16_384)
                c.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buffer); if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > MAX_BYTES) throw IOException("That is more than 16 MB of games. Import fewer at a time.")
                    }
                }
                return out.toString("UTF-8")
            } catch (e: java.net.UnknownHostException) {
                throw IOException("No internet connection", e)
            } finally { c.disconnect() }
        }

        /** `Retry-After` in seconds or as a date; at least the minute Lichess asks for. */
        private fun retryAfter(c: HttpURLConnection): Long {
            val seconds = c.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
            val wait = seconds?.let { it.coerceIn(0, 86_400) * 1000 } ?: (c.getHeaderFieldDate("Retry-After", 0) - System.currentTimeMillis())
            return wait.coerceIn(PAUSE_MILLIS, 86_400_000L)
        }
    }
}
