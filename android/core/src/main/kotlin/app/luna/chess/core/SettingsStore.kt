package app.luna.chess.core

import app.luna.chess.core.model.Level
import kotlinx.coroutines.flow.StateFlow

/**
 * User preferences: every desktop settings key and range plus the phone keys (SPEC-ANDROID 3.7).
 * [update] is a partial update: change only the fields you need with `copy`. Implementations clamp out
 * of range values with [Settings.clamped] before storing.
 */
interface SettingsStore {
    val settings: StateFlow<Settings>
    suspend fun update(transform: (Settings) -> Settings)
}

enum class OrientationPref(val label: String) {
    AUTO("Side to move at the start"), WHITE("White at bottom"), BLACK("Black at bottom"),
}

enum class ThemeMode(val label: String) { SYSTEM("Follow system"), LIGHT("Light"), DARK("Dark") }

enum class BoardTheme(val label: String) { LUNA("Luna slate"), GREEN("Green"), WOOD("Wood"), BLUE("Blue") }

enum class PieceSize(val label: String, val scale: Float) { SMALL("Small", 0.8f), MEDIUM("Medium", 0.9f), LARGE("Large", 1f) }

enum class Coordinates(val label: String) { INSIDE("Inside the board"), OUTSIDE("Outside the board"), OFF("Hidden") }

data class BoardPrefs(
    val theme: BoardTheme = BoardTheme.LUNA,
    val pieceSize: PieceSize = PieceSize.MEDIUM,
    val coordinates: Coordinates = Coordinates.INSIDE,
    val bestMoveArrow: Boolean = true,
    val animation: Boolean = true,
    val sounds: Boolean = true,
)

data class Settings(
    val defaultLevel: Level = Level.INTERMEDIATE,
    val depth: Int = 18,
    val multiPv: Int = 3,
    val reviewDepth: Int = 16,
    val showThreats: Boolean = false,
    val narratorMode: NarratorMode = NarratorMode.MODEL,
    val narratorModelFile: String? = null,
    val orientation: OrientationPref = OrientationPref.AUTO,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val humanRating: Int = 1500,
    val board: BoardPrefs = BoardPrefs(),
    // ---- Phone keys (SPEC-ANDROID 3.7) ----
    /** Stockfish `Threads` for interactive analysis (evidence, Socratic, review and play always use 1). */
    val engineThreads: Int = 2,
    /** Stockfish `Hash` in MB. */
    val engineHashMb: Int = 32,
    /** Minutes without a narration before the local model is unloaded to free RAM. */
    val narratorIdleMinutes: Int = 5,
    /** Review at a lower depth and MultiPV 1 to save battery and heat. */
    val quickReview: Boolean = false,
    /** Index into [PlayStrength.LADDER] for the Play tab. */
    val playLevel: Int = PlayStrength.DEFAULT_LEVEL,
) {
    /** The same value with every number moved into its allowed range. */
    fun clamped(): Settings = copy(
        depth = depth.coerceIn(DEPTH_RANGE),
        multiPv = multiPv.coerceIn(MULTIPV_RANGE),
        reviewDepth = reviewDepth.coerceIn(REVIEW_DEPTH_RANGE),
        humanRating = if (humanRating in HUMAN_RATINGS) humanRating else 1500,
        engineThreads = engineThreads.coerceIn(ENGINE_THREADS_RANGE),
        engineHashMb = engineHashMb.coerceIn(ENGINE_HASH_RANGE),
        narratorIdleMinutes = narratorIdleMinutes.coerceIn(NARRATOR_IDLE_RANGE),
        playLevel = playLevel.coerceIn(PlayStrength.LADDER.indices),
    )

    val playStrength: PlayStrength get() = PlayStrength.LADDER[playLevel.coerceIn(PlayStrength.LADDER.indices)]

    companion object {
        val DEPTH_RANGE = 8..30
        val MULTIPV_RANGE = 1..5
        val REVIEW_DEPTH_RANGE = 10..24
        val HUMAN_RATINGS = listOf(1100, 1300, 1500, 1700, 1900)
        val ENGINE_THREADS_RANGE = 1..4
        val ENGINE_HASH_RANGE = 16..128
        val NARRATOR_IDLE_RANGE = 1..30
    }
}
