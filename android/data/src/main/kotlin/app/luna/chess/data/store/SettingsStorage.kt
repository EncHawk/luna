package app.luna.chess.data.store

import android.database.sqlite.SQLiteDatabase
import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.BoardTheme
import app.luna.chess.core.Coordinates
import app.luna.chess.core.NarratorMode
import app.luna.chess.core.OrientationPref
import app.luna.chess.core.PieceSize
import app.luna.chess.core.Settings
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.SoundSet
import app.luna.chess.core.ThemeMode
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Side
import app.luna.chess.data.db.inTransaction
import app.luna.chess.data.db.queryRows
import app.luna.chess.data.db.write
import app.luna.chess.data.json.Json
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The `settings` table: desktop key → `value_json` (port of server/db/repos/settings.ts). */
interface SettingsTable {
    fun read(): Map<String, String>
    /** Writes the given keys only (a partial save, like the desktop). */
    fun save(values: Map<String, String>)
}

object SettingsSql {
    const val READ = "SELECT key,value_json FROM settings"
    // Desktop statements, verbatim.
    const val WRITE = "INSERT INTO settings VALUES (?,?) ON CONFLICT(key) DO UPDATE SET value_json=excluded.value_json"
}

class SqliteSettingsTable(private val db: SQLiteDatabase) : SettingsTable {
    override fun read(): Map<String, String> =
        db.queryRows(SettingsSql.READ) { it.string("key") to it.string("value_json") }.toMap(LinkedHashMap())

    override fun save(values: Map<String, String>) = db.inTransaction {
        for ((k, v) in values) db.write(SettingsSql.WRITE, k, v)
    }
}

/**
 * [Settings] ↔ desktop settings rows. Desktop keys and values (settingsSchema) are kept so a desktop can read
 * the table; the phone keys (SPEC-ANDROID 3.7) are extra rows. Unknown or damaged values fall back to the phone
 * defaults, and every number is clamped.
 */
object SettingsCodec {
    const val DEFAULT_LEVEL = "defaultLevel"
    const val DEPTH = "depth"
    const val MULTIPV = "multipv"
    const val REVIEW_DEPTH = "reviewDepth"
    const val NARRATOR_MODE = "narratorMode"
    const val NARRATOR_MODEL_FILE = "narratorModelFile"
    const val HUMAN_RATING = "humanRating"
    const val SHOW_THREATS = "showThreats"
    const val ORIENTATION = "orientation"
    const val THEME = "theme"
    const val BOARD = "board"
    // Phone keys.
    const val ENGINE_THREADS = "engineThreads"
    const val ENGINE_HASH_MB = "engineHashMb"
    const val NARRATOR_IDLE_MINUTES = "narratorIdleMinutes"
    const val QUICK_REVIEW = "quickReview"
    const val PLAY_LEVEL = "playLevel"
    const val PLAY_SIDE = "playSide"

    val DESKTOP_KEYS = listOf(DEFAULT_LEVEL, DEPTH, MULTIPV, REVIEW_DEPTH, NARRATOR_MODE, NARRATOR_MODEL_FILE, HUMAN_RATING, SHOW_THREATS, ORIENTATION, THEME, BOARD)
    val PHONE_KEYS = listOf(ENGINE_THREADS, ENGINE_HASH_MB, NARRATOR_IDLE_MINUTES, QUICK_REVIEW, PLAY_LEVEL, PLAY_SIDE)

    /** `auto` is what the desktop schema maps to White, so a desktop reading this row still gets a valid value. */
    fun orientation(o: OrientationPref) = when (o) { OrientationPref.AUTO -> "auto"; OrientationPref.WHITE -> "w"; OrientationPref.BLACK -> "b" }
    fun orientation(code: String?) = when (code) { "w" -> OrientationPref.WHITE; "b" -> OrientationPref.BLACK; "auto" -> OrientationPref.AUTO; else -> null }

    fun boardTheme(t: BoardTheme) = t.name.lowercase()
    fun boardTheme(code: String?) = BoardTheme.entries.firstOrNull { it.name.lowercase() == code }

    private const val RANDOM = "random"

    private inline fun <reified E : Enum<E>> enumOf(code: Any?): E? = enumValues<E>().firstOrNull { it.name.lowercase() == code }

    fun encode(s: Settings): LinkedHashMap<String, String> {
        val v = LinkedHashMap<String, Any?>()
        v[DEFAULT_LEVEL] = s.defaultLevel.name.lowercase()
        v[DEPTH] = s.depth
        v[MULTIPV] = s.multiPv
        v[REVIEW_DEPTH] = s.reviewDepth
        v[NARRATOR_MODE] = s.narratorMode.name.lowercase()
        v[NARRATOR_MODEL_FILE] = s.narratorModelFile
        v[HUMAN_RATING] = s.humanRating
        v[SHOW_THREATS] = s.showThreats
        v[ORIENTATION] = orientation(s.orientation)
        v[THEME] = s.theme.name.lowercase()
        v[BOARD] = linkedMapOf(
            "theme" to boardTheme(s.board.theme), "pieceSize" to s.board.pieceSize.name.lowercase(),
            "coordinates" to s.board.coordinates.name.lowercase(), "animation" to s.board.animation,
            "sounds" to s.board.sounds, "soundSet" to s.board.soundSet.name.lowercase(), "bestMoveArrow" to s.board.bestMoveArrow,
        )
        v[ENGINE_THREADS] = s.engineThreads
        v[ENGINE_HASH_MB] = s.engineHashMb
        v[NARRATOR_IDLE_MINUTES] = s.narratorIdleMinutes
        v[QUICK_REVIEW] = s.quickReview
        v[PLAY_LEVEL] = s.playLevel
        v[PLAY_SIDE] = s.playSide?.name?.lowercase() ?: RANDOM
        return v.mapValuesTo(LinkedHashMap()) { Json.write(it.value) }
    }

    fun decode(rows: Map<String, String>): Settings {
        val d = Settings()
        val v = rows.mapValues { Json.parseOrNull(it.value) }
        fun int(key: String, default: Int) = (v[key] as? Number)?.let { n -> n.toDouble().takeIf { it == Math.rint(it) }?.toInt() } ?: default
        fun bool(key: String, default: Boolean) = v[key] as? Boolean ?: default
        val board: Map<String, Any?>? = (v[BOARD] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }
        val b = d.board
        return Settings(
            defaultLevel = enumOf<Level>(v[DEFAULT_LEVEL]) ?: d.defaultLevel,
            depth = int(DEPTH, d.depth),
            multiPv = int(MULTIPV, d.multiPv),
            reviewDepth = int(REVIEW_DEPTH, d.reviewDepth),
            showThreats = bool(SHOW_THREATS, d.showThreats),
            narratorMode = enumOf<NarratorMode>(v[NARRATOR_MODE]) ?: d.narratorMode,
            narratorModelFile = if (rows.containsKey(NARRATOR_MODEL_FILE)) v[NARRATOR_MODEL_FILE] as? String else d.narratorModelFile,
            orientation = orientation(v[ORIENTATION] as? String) ?: d.orientation,
            theme = enumOf<ThemeMode>(v[THEME]) ?: d.theme,
            humanRating = int(HUMAN_RATING, d.humanRating),
            board = BoardPrefs(
                theme = boardTheme(board?.get("theme") as? String) ?: b.theme,
                pieceSize = enumOf<PieceSize>(board?.get("pieceSize")) ?: b.pieceSize,
                coordinates = enumOf<Coordinates>(board?.get("coordinates")) ?: b.coordinates,
                bestMoveArrow = board?.get("bestMoveArrow") as? Boolean ?: b.bestMoveArrow,
                animation = board?.get("animation") as? Boolean ?: b.animation,
                sounds = board?.get("sounds") as? Boolean ?: b.sounds,
                soundSet = enumOf<SoundSet>(board?.get("soundSet")) ?: b.soundSet,
            ),
            engineThreads = int(ENGINE_THREADS, d.engineThreads),
            engineHashMb = int(ENGINE_HASH_MB, d.engineHashMb),
            narratorIdleMinutes = int(NARRATOR_IDLE_MINUTES, d.narratorIdleMinutes),
            quickReview = bool(QUICK_REVIEW, d.quickReview),
            playLevel = int(PLAY_LEVEL, d.playLevel),
            playSide = if (v[PLAY_SIDE] == RANDOM) null else enumOf<Side>(v[PLAY_SIDE]) ?: d.playSide,
        ).clamped()
    }

    /** The rows whose stored value differs between two settings (what a partial save writes). */
    fun changes(old: Settings, new: Settings): Map<String, String> {
        val before = encode(old)
        return encode(new).filter { (k, value) -> before[k] != value }
    }
}

/**
 * [SettingsStore] on the settings table. [load] reads the table once (off the main thread); until then
 * [settings] holds the defaults. Updates are clamped, serialized and written as a partial save.
 */
class StoredSettingsStore(
    private val table: SettingsTable,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : SettingsStore {
    private val state = MutableStateFlow(Settings())
    private val mutex = Mutex()
    private var loaded = false

    override val settings: StateFlow<Settings> = state.asStateFlow()

    suspend fun load(): Settings = mutex.withLock { ensureLoaded() }

    override suspend fun update(transform: (Settings) -> Settings) {
        mutex.withLock {
            val old = ensureLoaded()
            val next = transform(old).clamped()
            val changes = SettingsCodec.changes(old, next)
            if (changes.isNotEmpty()) withContext(io) { table.save(changes) }
            state.value = next
        }
    }

    private suspend fun ensureLoaded(): Settings {
        if (!loaded) {
            state.value = withContext(io) { SettingsCodec.decode(table.read()) }
            loaded = true
        }
        return state.value
    }
}
