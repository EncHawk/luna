package app.luna.chess.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.luna.chess.coach.pgn.Pgn
import app.luna.chess.core.GameSource
import app.luna.chess.core.ReviewStatus
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.LunaDatabase
import app.luna.chess.data.db.Migrations
import app.luna.chess.data.db.SqlScript
import app.luna.chess.data.db.UnsupportedSchemaException
import app.luna.chess.data.store.AnalysisCacheSql
import app.luna.chess.data.store.CardSchedule
import app.luna.chess.data.store.CardSource
import app.luna.chess.data.store.DataException
import app.luna.chess.data.store.GradeInput
import app.luna.chess.data.store.GradeOutcome
import app.luna.chess.data.store.NarrationEntry
import app.luna.chess.data.store.SqliteAnalysisCache
import app.luna.chess.data.store.SqliteNarrationCache
import app.luna.chess.data.store.SqliteSettingsTable
import app.luna.chess.data.store.StoredReviewPly
import app.luna.chess.data.store.StoredSettingsStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** A9 device tests: the verbatim migrations and every store on the phone's own SQLite. */
@RunWith(AndroidJUnit4::class)
class DatabaseRoundTripTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = ArrayList<String>()
    private lateinit var data: LunaData
    private val db: SQLiteDatabase get() = data.database.writableDatabase

    private fun fileName() = "a9-${UUID.randomUUID()}.db".also { files += it }

    @Before fun open() { data = LunaData(context, name = null) }

    @After fun close() {
        data.close()
        files.forEach { context.deleteDatabase(it) }
    }

    private fun scalar(sql: String): String? = db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun game(source: String = "a"): app.luna.chess.core.Game =
        data.games.save(Pgn.parsePgnText("[White \"A\"]\n[Black \"B\"]\n\n1. e4 e5 2. Nf3 Nc6 *").single(), GameSource.PGN, source, Side.WHITE)

    @Test fun freshDatabaseHasTheDesktopSchemaPlusThePhoneTable() {
        assertTrue("opens and migrates", db.isOpen)
        assertEquals(Migrations.DESKTOP.map { it.asset } + Migrations.PHONE.map { it.asset }, data.database.lastApplied)
        assertEquals("4", scalar("SELECT value FROM meta WHERE key='schema_version'"))
        assertEquals("1", scalar("SELECT value FROM meta WHERE key='phone_schema_version'"))
        for (table in listOf("meta", "analysis_cache", "games", "reviews", "review_plies", "cards", "card_log", "settings", "narration_cache")) {
            assertNotNull(table, scalar("SELECT name FROM sqlite_master WHERE type='table' AND name='$table'"))
        }
        assertEquals("1", scalar("PRAGMA foreign_keys"))
    }

    @Test fun reopeningIsIdempotent() {
        val name = fileName()
        LunaDatabase(context, name).apply { assertTrue(writableDatabase.isOpen); assertEquals(5, lastApplied.size); close() }
        LunaDatabase(context, name).apply { assertTrue(writableDatabase.isOpen); assertTrue(lastApplied.isEmpty()); close() }
    }

    @Test fun aDesktopDatabaseAtVersion2Continues() {
        val name = fileName()
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { raw ->
            for (file in listOf("001_init.sql", "005_review.sql")) {
                val sql = context.assets.open("migrations/$file").use { it.readBytes().toString(Charsets.UTF_8) }
                SqlScript.statements(sql).forEach(raw::execSQL)
            }
        }
        LunaDatabase(context, name).apply {
            assertTrue(writableDatabase.isOpen)
            assertEquals(listOf("migrations/007_deck.sql", "migrations/009_settings.sql", "migrations/phone/001_narration_cache.sql"), lastApplied)
            close()
        }
    }

    @Test fun anUnknownVersionIsRefused() {
        val name = fileName()
        context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { raw ->
            raw.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            raw.execSQL("INSERT INTO meta VALUES ('schema_version', '9')")
        }
        val helper = LunaDatabase(context, name)
        try { helper.writableDatabase.close(); fail("refused") } catch (_: UnsupportedSchemaException) {} finally { helper.close() }
    }

    @Test fun gamesSaveDedupeListAndCascade() {
        val g = game()
        assertEquals(g, data.games.save(Pgn.parsePgnText("1. d4 *").single(), GameSource.PGN, "a"))
        assertEquals(g, data.games.get(g.summary.id))
        val review = data.reviews.create(g.summary.id, g.plies.size, 16, 3, Side.WHITE)
        val listed = data.games.list().single()
        assertEquals(review, listed.reviewId)
        assertEquals(4, listed.plyCount)
        data.cards.add(listOf(CardSource("fen1", "e2e4", listOf("e2e4"), "a2a3", listOf("positional"), "opening", g.summary.id, 3)), 1000)

        assertTrue(data.games.remove(g.summary.id))
        assertNull("reviews cascade", data.reviews.get(review))
        val card = data.cards.due(10, 1000).single()
        assertNull("cards keep their position but lose the game", card.source.gameId)
        assertTrue(!data.games.remove(g.summary.id))
    }

    @Test fun reviewsTrackProgressAndInterruption() {
        val g = game()
        val id = data.reviews.create(g.summary.id, 4, 18, 2, null)
        assertEquals(listOf(id), data.reviews.interrupted())
        data.reviews.update(id, ReviewStatus.RUNNING, null, null)
        val ply = StoredReviewPly(1, Side.WHITE, "b", "a", "e2e4", "e4", 50.0, 52.0, 0.0, "best", "[]", "e2e4", "{}", "[]", "{\"ply\":1}")
        data.reviews.addPly(id, ply, 99.0, null)
        var r = data.reviews.get(id)!!
        assertEquals(ReviewStatus.RUNNING, r.status); assertEquals(1, r.done); assertEquals(4, r.total)
        assertEquals(listOf(ply), r.plies); assertEquals(99.0, r.accuracyWhite!!, 0.0); assertNull(r.finishedAt)
        data.reviews.update(id, ReviewStatus.DONE, 95.5, 90.0)
        r = data.reviews.get(id)!!
        assertNotNull(r.finishedAt); assertTrue(data.reviews.interrupted().isEmpty())
        assertEquals(id, data.reviews.latestForGame(g.summary.id))
    }

    private data class Outcome(override val correct: Boolean, override val schedule: CardSchedule) : GradeOutcome

    @Test fun cardsAddGradeAndStats() {
        val now = System.currentTimeMillis()
        val sources = (1..22).map { CardSource("fen$it", "e2e4", listOf("e2e4"), "a2a3", listOf("hung_piece"), "middlegame", null, null) }
        assertEquals(22, data.cards.add(sources, now).created)
        assertEquals("deduplicated by FEN", 0, data.cards.add(sources.take(3), now).created)
        assertEquals("20 new cards a day", 20, data.cards.due(50, now).size)

        val first = data.cards.due(1, now).single()
        val graded = data.cards.grade(first.id, GradeInput("e2e4", 1200, 0), now) { _, input, at ->
            Outcome(input.move == first.source.bestUci, CardSchedule(at + 86_400_000, 1, 2.5, 1, 0, 5))
        }
        assertTrue(graded.correct)
        assertEquals(19, data.cards.newRemaining(now))
        assertEquals(5, data.cards.get(first.id)!!.schedule.lastQuality)
        try { data.cards.grade<Outcome>(first.id, GradeInput("e2e4", 1, 0), now) { _, _, _ -> error("not called") }; fail() } catch (e: DataException) {
            assertEquals("bad_request", e.code)
        }
        try { data.cards.grade<Outcome>("missing", GradeInput("e2e4", 1, 0), now) { _, _, _ -> error("not called") }; fail() } catch (e: DataException) {
            assertEquals("not_found", e.code)
        }
        val stats = data.cards.stats(now)
        assertEquals(22, stats.total); assertEquals(19, stats.due); assertEquals(22, stats.byTag["hung_piece"])
        assertEquals(22, stats.byPhase["middlegame"]); assertEquals("hung_piece", stats.recurringPattern)
    }

    @Test fun analysisCacheKeepsTheDeepestAndPrunes() {
        val cache = SqliteAnalysisCache(db, limit = 2)
        val fen = "8/8/8/4k3/8/8/8/4K3 w - - 0 1"
        val key = AnalysisCacheSql.cacheKey(fen, "sf", 3)
        cache.put(key, fen, "sf", 20, 3, "{\"depth\":20}")
        cache.put(key, fen, "sf", 18, 3, "{\"depth\":18}")
        assertEquals("{\"depth\":20}", cache.find(fen, "sf", 18, 3) { it })
        assertNull("not deep enough", cache.find(fen, "sf", 22, 3) { it })
        assertNull("damaged rows are skipped", cache.find<String>(fen, "sf", 18, 3) { null })
        cache.put("k2", "f2", "sf", 10, 1, "{}"); cache.put("k3", "f3", "sf", 10, 1, "{}")
        assertEquals("2", scalar("SELECT COUNT(*) FROM analysis_cache"))
    }

    @Test fun narrationCacheAndSettingsRoundTrip() = runTest {
        val narrations = SqliteNarrationCache(db, limit = 1)
        narrations.put("k1", NarrationEntry("one", "model", "[]", "{}"))
        assertEquals(NarrationEntry("one", "model", "[]", "{}"), narrations.get("k1"))
        narrations.put("k2", NarrationEntry("two", "template", "[]", "{}"))
        assertNull("pruned to the limit", narrations.get("k1"))

        val store = StoredSettingsStore(SqliteSettingsTable(db))
        store.update { it.copy(depth = 25, engineThreads = 4) }
        val reread = StoredSettingsStore(SqliteSettingsTable(db)).load()
        assertEquals(25, reread.depth); assertEquals(4, reread.engineThreads)
        assertEquals("25", scalar("SELECT value_json FROM settings WHERE key='depth'"))
    }
}
