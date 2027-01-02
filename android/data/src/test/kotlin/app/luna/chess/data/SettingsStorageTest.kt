package app.luna.chess.data

import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.Coordinates
import app.luna.chess.core.NarratorMode
import app.luna.chess.core.OrientationPref
import app.luna.chess.core.PieceSize
import app.luna.chess.core.Settings
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Level
import app.luna.chess.data.store.SettingsCodec
import app.luna.chess.data.store.SettingsTable
import app.luna.chess.data.store.StoredSettingsStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCodecTest {
    private val custom = Settings(
        defaultLevel = Level.ADVANCED, depth = 22, multiPv = 2, reviewDepth = 20, showThreats = true,
        narratorMode = NarratorMode.HYBRID, narratorModelFile = "lfm2.5-350m-q4_k_m.gguf", orientation = OrientationPref.BLACK,
        theme = ThemeMode.DARK, humanRating = 1900,
        board = BoardPrefs(BoardTheme.WOOD, PieceSize.LARGE, Coordinates.OUTSIDE, bestMoveArrow = false, animation = false, sounds = false, soundSet = app.luna.chess.core.SoundSet.GLASS),
        engineThreads = 3, engineHashMb = 64, narratorIdleMinutes = 12, quickReview = true, playLevel = 6, playSide = null,
    )

    @Test fun rowsUseTheDesktopKeysAndValues() {
        val rows = SettingsCodec.encode(custom)
        assertEquals(SettingsCodec.DESKTOP_KEYS + SettingsCodec.PHONE_KEYS, rows.keys.toList())
        assertEquals("\"advanced\"", rows["defaultLevel"])
        assertEquals("2", rows["multipv"])
        assertEquals("\"hybrid\"", rows["narratorMode"])
        assertEquals("\"b\"", rows["orientation"])
        assertEquals("\"dark\"", rows["theme"])
        assertEquals("{\"theme\":\"wood\",\"pieceSize\":\"large\",\"coordinates\":\"outside\",\"animation\":false,\"sounds\":false,\"soundSet\":\"glass\",\"bestMoveArrow\":false}", rows["board"])
        val defaults = SettingsCodec.encode(Settings())
        assertEquals("the desktop reads 'auto' as White", "\"auto\"", defaults["orientation"])
        assertEquals("the desktop's default board", "\"violet\"", Regex("\"theme\":(\"\\w+\")").find(defaults.getValue("board"))!!.groupValues[1])
        assertEquals("null", defaults["narratorModelFile"])
    }

    @Test fun decodeRoundTripsAndReadsDesktopRows() {
        assertEquals(custom, SettingsCodec.decode(SettingsCodec.encode(custom)))
        assertEquals(Settings(), SettingsCodec.decode(emptyMap()))
        // A row set written by the desktop: no phone keys, a partial board, the desktop's own theme names.
        val desktop = SettingsCodec.decode(mapOf("depth" to "24", "orientation" to "\"w\"", "board" to "{\"theme\":\"slate\",\"sounds\":true}", "narratorModelFile" to "null"))
        assertEquals(24, desktop.depth)
        assertEquals(OrientationPref.WHITE, desktop.orientation)
        assertEquals(BoardTheme.SLATE, desktop.board.theme)
        assertEquals("missing board fields keep the phone defaults", BoardPrefs().pieceSize, desktop.board.pieceSize)
        assertNull(desktop.narratorModelFile)
        assertEquals(Settings().engineThreads, desktop.engineThreads)
    }

    @Test fun damagedOrOutOfRangeValuesAreRepaired() {
        val s = SettingsCodec.decode(mapOf(
            "depth" to "99", "multipv" to "\"three\"", "reviewDepth" to "{bad", "humanRating" to "1600", "engineThreads" to "0",
            "engineHashMb" to "1e9", "playLevel" to "-4", "defaultLevel" to "\"grandmaster\"", "showThreats" to "1", "depth2" to "5",
        ))
        assertEquals(Settings.DEPTH_RANGE.last, s.depth)
        assertEquals(Settings().multiPv, s.multiPv)
        assertEquals(Settings().reviewDepth, s.reviewDepth)
        assertEquals("not a desktop rating step", 1500, s.humanRating)
        assertEquals(1, s.engineThreads)
        assertEquals(Settings.ENGINE_HASH_RANGE.last, s.engineHashMb)
        assertEquals(0, s.playLevel)
        assertEquals(Level.INTERMEDIATE, s.defaultLevel)
        assertEquals("only a JSON boolean is a boolean", false, s.showThreats)
    }

    @Test fun changesListOnlyDifferentRows() {
        assertTrue(SettingsCodec.changes(Settings(), Settings()).isEmpty())
        assertEquals(setOf("depth", "board"), SettingsCodec.changes(Settings(), Settings(depth = 20, board = BoardPrefs(sounds = false))).keys)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class StoredSettingsStoreTest {
    private class MapTable(val rows: MutableMap<String, String> = LinkedHashMap()) : SettingsTable {
        val saves = ArrayList<Map<String, String>>()
        override fun read(): Map<String, String> = LinkedHashMap(rows)
        override fun save(values: Map<String, String>) { saves += values; rows.putAll(values) }
    }

    @Test fun updatesArePartialClampedAndPersisted() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        val table = MapTable(linkedMapOf("depth" to "20"))
        val store = StoredSettingsStore(table, io)
        assertEquals("defaults until loaded", Settings(), store.settings.value)
        assertEquals(20, store.load().depth)

        store.update { it.copy(engineHashMb = 4096, quickReview = true) }
        assertEquals(Settings.ENGINE_HASH_RANGE.last, store.settings.value.engineHashMb)
        assertEquals(listOf(mapOf("engineHashMb" to "128", "quickReview" to "true")), table.saves)

        store.update { it }
        assertEquals("no change, no write", 1, table.saves.size)

        val reopened = StoredSettingsStore(table, io)
        val again = reopened.load()
        assertEquals(20, again.depth); assertEquals(128, again.engineHashMb); assertTrue(again.quickReview)
    }

    @Test fun updateBeforeLoadStartsFromStoredValues() = runTest {
        val table = MapTable(linkedMapOf("multipv" to "5"))
        val store = StoredSettingsStore(table, StandardTestDispatcher(testScheduler))
        store.update { it.copy(depth = it.depth + 1) }
        assertEquals(5, store.settings.value.multiPv)
        assertEquals(Settings().depth + 1, store.settings.value.depth)
    }
}
