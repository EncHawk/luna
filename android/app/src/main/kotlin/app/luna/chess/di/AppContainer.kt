package app.luna.chess.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.luna.chess.core.ChessGame
import app.luna.chess.core.DailyPuzzles
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.Feature
import app.luna.chess.core.FeatureGate
import app.luna.chess.core.ModelStore
import app.luna.chess.core.Luna
import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.PhoneV1Features
import app.luna.chess.core.ReviewOptions
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.Settings
import app.luna.chess.core.model.Side
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.SocraticCoach
import app.luna.chess.core.fake.FakeLuna
import app.luna.chess.integration.CoachChessGame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Service locator for the domain interfaces: [app.luna.chess.services.LocalContainer] in the app, [FakeAppContainer] in previews and tests. */
/** What the loading screen waits for, in order. [READY] also covers a phone on which Stockfish cannot run. */
enum class Startup { SETTINGS, ENGINE, READY }

interface AppContainer {
    val chess: ChessGame
    /** Stockfish on this phone: play, training and openings. */
    val engine: EngineAnalysis
    /** The Stockfish behind the Analyze tab and game reviews. */
    val gameEngine: EngineAnalysis get() = engine
    /** [gameEngine], reviews and Luna run in the cloud, so the phone needs no model. */
    val cloud: Boolean get() = false
    val luna: Luna
    val models: ModelStore
    val reviews: ReviewRepository
    val deck: DeckRepository
    val settings: SettingsStore
    val socratic: SocraticCoach
    val openings: OpeningPrep
    val daily: DailyPuzzles

    /** Feature gating (SPEC-ANDROID 2.1): only navigation and ViewModel entry points ask it. */
    val features: FeatureGate

    /** PGN text received through the share sheet, waiting for the Import dialog. */
    val inbox: SharedInbox

    /** Sample services have nothing to load. */
    val startup: StateFlow<Startup> get() = MutableStateFlow(Startup.READY)
}

fun AppContainer.enabled(feature: Feature) = features.isEnabled(feature)

/** Review options from Settings: quick review trades depth and lines for heat and battery. */
fun AppContainer.reviewOptions(side: Side? = null): ReviewOptions {
    val s = settings.settings.value
    return if (s.quickReview) ReviewOptions(depth = Settings.REVIEW_DEPTH_RANGE.first, multiPv = 1, side = side)
    else ReviewOptions(depth = s.reviewDepth, multiPv = s.multiPv, side = side)
}

/** One pending shared PGN at a time; the Import dialog takes it. */
class SharedInbox {
    private val _pgn = MutableStateFlow<String?>(null)
    val pgn: StateFlow<String?> = _pgn.asStateFlow()
    fun put(text: String) { _pgn.value = text }
    fun take(): String? = _pgn.value.also { _pgn.value = null }
}

/** Which rules core backs a [FakeAppContainer]. */
enum class ChessBinding { COACH, FAKE }

/** Which engine backs a [FakeAppContainer]. */
enum class EngineBinding { STOCKFISH, FAKE }

/**
 * Fakes for every service, except [chess] when [chessBinding] is [ChessBinding.COACH] and [engine] when
 * [engineBinding] is [EngineBinding.STOCKFISH] (built once, on first use, by [stockfish]; without a factory
 * the fake is used). The phone feature set (no Maia) is the default.
 */
class FakeAppContainer(
    private val fakes: FakeLuna = FakeLuna(),
    override val features: FeatureGate = PhoneV1Features,
    val chessBinding: ChessBinding = ChessBinding.FAKE,
    val engineBinding: EngineBinding = EngineBinding.FAKE,
    private val stockfish: (() -> EngineAnalysis)? = null,
) : AppContainer {
    override val inbox = SharedInbox()
    override val chess: ChessGame = when (chessBinding) {
        ChessBinding.COACH -> CoachChessGame()
        ChessBinding.FAKE -> fakes.chess
    }
    override val engine: EngineAnalysis by lazy {
        stockfish?.takeIf { engineBinding == EngineBinding.STOCKFISH }?.invoke() ?: fakes.engine
    }
    override val luna: Luna get() = fakes.luna
    override val models: ModelStore get() = fakes.models
    override val reviews: ReviewRepository get() = fakes.reviews
    override val deck: DeckRepository get() = fakes.deck
    override val settings: SettingsStore get() = fakes.settings
    override val socratic: SocraticCoach get() = fakes.socratic
    override val openings: OpeningPrep get() = fakes.openings
    override val daily: DailyPuzzles get() = fakes.daily
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }

/** ViewModel scoped to the current back-stack entry, built from the app container and its saved args. */
@Composable
inline fun <reified VM : ViewModel> lunaViewModel(crossinline create: (AppContainer, SavedStateHandle) -> VM): VM {
    val container = LocalAppContainer.current
    return viewModel(factory = viewModelFactory { initializer { create(container, createSavedStateHandle()) } })
}
