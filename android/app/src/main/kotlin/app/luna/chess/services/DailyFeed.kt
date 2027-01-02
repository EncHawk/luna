package app.luna.chess.services

import app.luna.chess.core.GameSite
import app.luna.chess.data.json.Json
import java.io.IOException
import java.time.YearMonth
import java.time.ZoneOffset

/** A finished game as its site lists it. [at] is its place in the site's list, [endedAt] when it was over. */
class Played(val sourceId: String, val at: Long, val endedAt: Long, val white: String, val black: String, val standard: Boolean, val pgn: String)

/** Unseen games, newest first. [more]: the asked range has older ones left; [oldest] is how far back this looked. */
class Found(val games: List<Played>, val newest: Long?, val oldest: Long?, val more: Boolean)

/** Reads an account's games from Lichess and chess.com, only the new ones, one request at a time. */
class DailyFeed(private val online: OnlineGames) {
    /** The account's name as the site writes it. Throws [IllegalArgumentException] when there is no such account. */
    suspend fun account(site: GameSite, username: String): String {
        val url = when (site) {
            GameSite.LICHESS -> "https://lichess.org/api/user/${OnlineGames.encode(username)}"
            GameSite.CHESSCOM -> "https://api.chess.com/pub/player/${OnlineGames.encode(username.lowercase())}"
        }
        val o = try { read(site) { Json.parse(online.text(url, JSON)).asObject() } } catch (e: SiteException) {
            if (e.code in GONE) throw IllegalArgumentException("${site.label} has no player with that name") else throw e
        }
        val closed = o["disabled"] == true || o["closed"] == true || (o["status"] as? String)?.startsWith("closed") == true
        require(!closed) { "That ${site.label} account is closed" }
        // chess.com's "username" is lower case; the profile address keeps the player's own spelling.
        return listOfNotNull((o["url"] as? String)?.substringAfterLast('/'), o["username"] as? String).firstOrNull { it.equals(username, true) } ?: username
    }

    /** Up to [max] games with since <= at <= until that are not in [seen]. */
    suspend fun games(site: GameSite, username: String, since: Long?, until: Long?, max: Int, seen: Set<String>): Found = when (site) {
        GameSite.LICHESS -> lichess(username, since, until, Picker(max, seen))
        GameSite.CHESSCOM -> chessCom(username, since, until, Picker(max, seen))
    }

    /** Lichess lists games by their start, so a correspondence game that ended lately can be far down the list. */
    suspend fun finishedLate(site: GameSite, username: String, startedBefore: Long, endedSince: Long, seen: Set<String>): List<Played> {
        if (site != GameSite.LICHESS) return emptyList()
        val query = "since=${maxOf(startedBefore - LATE_MILLIS, LICHESS_EPOCH)}&until=$startedBefore&max=$FIRST_PAGE&perfType=correspondence"
        return lichessPage(username, query).games.filter { it.endedAt >= endedSince && it.sourceId !in seen }
    }

    private class Picker(private val max: Int, private val seen: Set<String>) {
        private val looked = HashSet<String>()
        private val games = ArrayList<Played>()
        private var newest: Long? = null
        private var oldest: Long? = null

        /** False when this game is unseen but there is no room for it. */
        fun take(g: Played): Boolean {
            if (g.sourceId in looked) return true
            if (g.sourceId !in seen) { if (games.size == max) return false; games += g }
            looked += g.sourceId
            newest = maxOf(newest ?: g.at, g.at); oldest = minOf(oldest ?: g.at, g.at)
            return true
        }
        val lowest get() = oldest
        fun found(more: Boolean) = Found(games, newest, oldest, more)
    }

    // ---- Lichess ----

    private class Page(val games: List<Played>, val size: Int)

    private suspend fun lichess(username: String, since: Long?, until: Long?, picker: Picker): Found {
        var top = until
        var size = FIRST_PAGE
        repeat(MAX_PAGES) {
            val range = listOfNotNull(since?.let { "since=${maxOf(it, LICHESS_EPOCH)}" }, top?.let { "until=$it" }, "max=$size", "perfType=$STANDARD_SPEEDS")
            val page = lichessPage(username, range.joinToString("&"))
            for (g in page.games) if (!picker.take(g)) return picker.found(true)
            if (page.size < size) return picker.found(false)
            top = picker.lowest
            size = NEXT_PAGE
        }
        return picker.found(true)
    }

    private suspend fun lichessPage(username: String, query: String): Page = read(GameSite.LICHESS) {
        val url = "https://lichess.org/api/games/user/${OnlineGames.encode(username)}?$query&pgnInJson=true"
        val lines = online.text(url, NDJSON).lineSequence().filter { it.isNotBlank() }.toList()
        // One damaged line does not cost the others.
        val games = lines.mapNotNull { line -> runCatching { lichessGame(Json.parse(line).asObject()) }.getOrNull() }
        if (lines.isNotEmpty() && games.isEmpty()) throw IllegalArgumentException("no games")
        Page(games.sortedByDescending { it.at }, lines.size)
    }

    private fun lichessGame(o: Map<String, Any?>): Played {
        val name = { side: String -> (o["players"].asObject()[side] as? Map<*, *>)?.let { p ->
            (p["user"] as? Map<*, *>)?.get("name") as? String ?: p["aiLevel"]?.let { "Stockfish level $it" }
        } ?: "Anonymous" }
        val at = o.number("createdAt").toLong()
        return Played(o["id"] as String, at, (o["lastMoveAt"] as? Number)?.toLong() ?: at, name("white"), name("black"), o["variant"] == "standard", o["pgn"] as? String ?: "")
    }

    // ---- chess.com ----

    private suspend fun chessCom(username: String, since: Long?, until: Long?, picker: Picker): Found {
        val player = "https://api.chess.com/pub/player/${OnlineGames.encode(username.lowercase())}"
        val months = read(GameSite.CHESSCOM) { Json.parse(online.text("$player/games/archives", JSON)).asObject()["archives"].asList() }
            .mapNotNull { MONTH.find(it.toString())?.destructured?.let { (y, m) -> runCatching { YearMonth.of(y.toInt(), m.toInt()) }.getOrNull() } }
            .distinct().sortedDescending()
        for (month in months) {
            // A day on both sides, since the site does not say which clock its months follow.
            val start = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - DAY
            val end = month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + DAY
            if (until != null && start > until) continue
            if (since != null && end < since) break
            val body = online.text("$player/games/${month.year}/${"%02d".format(java.util.Locale.ROOT, month.monthValue)}", JSON)
            val listed = read(GameSite.CHESSCOM) { split(body) }.mapNotNull { text -> END.find(text)?.let { it.groupValues[1].toLong() * 1000 to text } }
                .filter { (at, _) -> (since == null || at >= since) && (until == null || at <= until) }.sortedByDescending { it.first }
            for ((at, text) in listed) {
                val game = runCatching { chessComGame(at, Json.parse(text).asObject()) }.getOrNull() ?: continue
                if (!picker.take(game)) return picker.found(true)
            }
        }
        return picker.found(false)
    }

    private fun chessComGame(at: Long, o: Map<String, Any?>): Played {
        val name = { side: String -> o[side].asObject()["username"] as String }
        return Played(o["url"] as String, at, at, name("white"), name("black"), o["rules"] == "chess", o["pgn"] as? String ?: "")
    }

    /** Runs [block]; an answer that is not what the site documents becomes a plain sentence. */
    private inline fun <T> read(site: GameSite, block: () -> T): T = try { block() } catch (e: IllegalArgumentException) {
        throw IOException("${site.label} sent an answer Luna cannot read", e)
    }

    companion object {
        /** Codes for an account that is not there (any more, or not under that name). */
        val GONE = setOf(301, 404, 410)
        private const val JSON = "application/json"
        private const val NDJSON = "application/x-ndjson"
        /** Speeds rather than variants, so Lichess leaves the variants out. */
        private const val STANDARD_SPEEDS = "ultraBullet,bullet,blitz,rapid,classical,correspondence"
        private const val LICHESS_EPOCH = 1_356_998_400_070L // the earliest time its API accepts
        private const val FIRST_PAGE = 21
        private const val NEXT_PAGE = 50
        private const val MAX_PAGES = 10
        private const val DAY = 86_400_000L
        private const val LATE_MILLIS = 90 * DAY
        private val MONTH = Regex("/(\\d{4})/(\\d{2})/?$")
        private val END = Regex("\"end_time\"\\s*:\\s*(\\d+)")
        private val LINK = Regex("^(?:https?://)?(?:www\\.)?(lichess\\.org|chess\\.com)(/.*)?$", RegexOption.IGNORE_CASE)
        private val LICHESS_PLAYER = Regex("^/@/([^/?#]+)")
        private val CHESSCOM_PLAYER = Regex("^/(?:[a-z]{2}(?:_[A-Z]{2})?/)?(?:member|games/archive)/([^/?#]+)")

        /** The account meant by a typed name, "@name" or profile link; a link also says which site it is on. */
        fun parse(site: GameSite, input: String): Pair<GameSite, String> {
            val text = input.trim { it.isWhitespace() || it.category == CharCategory.FORMAT }
            val link = LINK.find(text)
            val (where, name) = if (link == null) site to text.removePrefix("@").trim() else {
                val path = link.groupValues[2]
                if (link.groupValues[1].equals("lichess.org", true)) GameSite.LICHESS to LICHESS_PLAYER.find(path)?.groupValues?.get(1)
                else GameSite.CHESSCOM to CHESSCOM_PLAYER.find(path)?.groupValues?.get(1)
            }
            requireNotNull(name) { "That link is not a player's page" }
            require(OnlineGames.USERNAME.matches(name)) { "Enter a ${where.label} username" }
            return where to name
        }

        /** The texts of the objects in chess.com's "games" list, without building a tree of a whole month. */
        internal fun split(body: String): List<String> {
            val key = body.indexOf("\"games\"")
            var i = if (key < 0) -1 else body.indexOf('[', key)
            require(i >= 0) { "no games" }
            val out = ArrayList<String>()
            var depth = 0
            var start = 0
            var quoted = false
            while (++i < body.length) {
                val c = body[i]
                if (quoted) { if (c == '\\') i++ else if (c == '"') quoted = false } else when (c) {
                    '"' -> quoted = true
                    '{' -> if (depth++ == 0) start = i
                    '}' -> if (--depth == 0) out += body.substring(start, i + 1)
                    ']' -> if (depth == 0) return out
                }
            }
            throw IllegalArgumentException("cut short")
        }
    }
}
