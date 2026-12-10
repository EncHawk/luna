package app.luna.chess.core

import app.luna.chess.core.model.Level
import kotlinx.coroutines.flow.StateFlow

/** User preferences (the web app's settings table). The real one will be DataStore/SQLite backed. */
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
) {
    companion object {
        val DEPTH_RANGE = 8..30
        val MULTIPV_RANGE = 1..5
        val REVIEW_DEPTH_RANGE = 10..24
        val HUMAN_RATINGS = listOf(1100, 1300, 1500, 1700, 1900)
    }
}
