package app.luna.chess.core

import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Side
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

/** The desktop's boards; colours are 0xRRGGBB (web/styles/board.css). */
enum class BoardTheme(val label: String, val light: Int, val dark: Int, val lastMove: Int) {
    VIOLET("Violet", 0xb5b2e0, 0x5b43d6, 0xf58ce8), MIDNIGHT("Midnight", 0x9a94c8, 0x4d4688, 0x46d6c8), DUSK("Dusk", 0xd6ccdd, 0x8d7ba3, 0xff9d73),
    CORAL("Coral", 0xfbdcd0, 0xe07f63, 0xffd84f), MINT("Mint", 0xd8f2e7, 0x43a68c, 0xffe066), ICE("Ice", 0xe8f2f9, 0x7fb0d3, 0xb39bff),
    SAND("Sand", 0xf1e6cf, 0xc8a66d, 0x7fc8a9), MONO("Mono", 0xdadae0, 0x777783, 0xa58bff), GREEN("Green", 0xdee5ce, 0x719588, 0xe5cf44),
    WOOD("Wood", 0xecd8b8, 0xa9805a, 0xe5cf44), BLUE("Blue", 0xdfe7f0, 0x7d98b5, 0xe5cf44), SLATE("Slate", 0xd9dcdf, 0x8a9198, 0xe5cf44),
}

enum class SoundSet(val label: String) { WOOD("Wood"), FELT("Felt"), GLASS("Glass"), ARCADE("Arcade") }

enum class PieceSize(val label: String, val scale: Float) { SMALL("Small", 0.8f), MEDIUM("Medium", 0.9f), LARGE("Large", 1f) }

enum class Coordinates(val label: String) { INSIDE("Inside the board"), OUTSIDE("Outside the board"), OFF("Hidden") }

data class BoardPrefs(
    val theme: BoardTheme = BoardTheme.VIOLET,
    val pieceSize: PieceSize = PieceSize.MEDIUM,
    val coordinates: Coordinates = Coordinates.INSIDE,
    val bestMoveArrow: Boolean = true,
    val animation: Boolean = true,
    val sounds: Boolean = true,
    val soundSet: SoundSet = SoundSet.WOOD,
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
    /** Minutes without a question before the local model is unloaded to free RAM. */
    val narratorIdleMinutes: Int = 5,
    /** Review at a lower depth and MultiPV 1 to save battery and heat. */
    val quickReview: Boolean = false,
    /** Index into [PlayStrength.LADDER] for the Play tab. */
    val playLevel: Int = PlayStrength.DEFAULT_LEVEL,
    /** The colour for the next game in the Play tab; null draws one. */
    val playSide: Side? = Side.WHITE,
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
        /** Deep enough to trust, quick enough to wait for. The cloud keeps results at these depths (cloud/engine_server.py). */
        val RECOMMENDED_DEPTH = 18..22
        val MULTIPV_RANGE = 1..5
        val REVIEW_DEPTH_RANGE = 10..24
        val HUMAN_RATINGS = listOf(1100, 1300, 1500, 1700, 1900)
        val ENGINE_THREADS_RANGE = 1..4
        val ENGINE_HASH_RANGE = 16..128
        val NARRATOR_IDLE_RANGE = 1..30
    }
}
