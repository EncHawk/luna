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
import app.luna.chess.core.DeckRepository
import app.luna.chess.core.EngineAnalysis
import app.luna.chess.core.Feature
import app.luna.chess.core.FeatureGate
import app.luna.chess.core.ModelStore
import app.luna.chess.core.Narrator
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

/**
 * Service locator for the domain interfaces. Today every service is a fake from :core; later workers swap
 * in the NDK Stockfish engine and the JNI llama.cpp narrator here without touching any screen.
 */
interface AppContainer {
    val chess: ChessGame
    val engine: EngineAnalysis
    val narrator: Narrator
    val models: ModelStore
    val reviews: ReviewRepository
    val deck: DeckRepository
    val settings: SettingsStore
    val socratic: SocraticCoach

    /** Feature gating (SPEC-ANDROID 2.1): only navigation and ViewModel entry points ask it. */
    val features: FeatureGate

    /** PGN text received through the share sheet, waiting for the Import dialog. */
    val inbox: SharedInbox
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

/**
 * Which rules core backs [AppContainer.chess]. Integration milestone I1 swaps the fake for `:coach`; the
 * fake stays as a fallback binding (SPEC-ANDROID 2.1: "Use fake engine/narrator" for UI work).
 */
enum class ChessBinding { COACH, FAKE }

/**
 * Which engine backs [AppContainer.engine]. Integration milestone I2 binds Stockfish from `:engine`
 * (`StockfishService`); the fake stays as a fallback binding, like [ChessBinding.FAKE].
 */
enum class EngineBinding { STOCKFISH, FAKE }

/**
 * Fakes for every service, except [chess] when [chessBinding] is [ChessBinding.COACH] and [engine] when
 * [engineBinding] is [EngineBinding.STOCKFISH] (built once, on first use, by [stockfish]; without a factory
 * the fake is used). The phone v1 feature set (no network, no Maia) is the default.
 */
class FakeAppContainer(
    private val luna: FakeLuna = FakeLuna(),
    override val features: FeatureGate = PhoneV1Features,
    val chessBinding: ChessBinding = ChessBinding.FAKE,
    val engineBinding: EngineBinding = EngineBinding.FAKE,
    private val stockfish: (() -> EngineAnalysis)? = null,
) : AppContainer {
    override val inbox = SharedInbox()
    override val chess: ChessGame = when (chessBinding) {
        ChessBinding.COACH -> CoachChessGame()
        ChessBinding.FAKE -> luna.chess
    }
    override val engine: EngineAnalysis by lazy {
        stockfish?.takeIf { engineBinding == EngineBinding.STOCKFISH }?.invoke() ?: luna.engine
    }
    override val narrator: Narrator get() = luna.narrator
    override val models: ModelStore get() = luna.models
    override val reviews: ReviewRepository get() = luna.reviews
    override val deck: DeckRepository get() = luna.deck
    override val settings: SettingsStore get() = luna.settings
    override val socratic: SocraticCoach get() = luna.socratic
}

val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("AppContainer not provided") }

/** ViewModel scoped to the current back-stack entry, built from the app container and its saved args. */
@Composable
inline fun <reified VM : ViewModel> lunaViewModel(crossinline create: (AppContainer, SavedStateHandle) -> VM): VM {
    val container = LocalAppContainer.current
    return viewModel(factory = viewModelFactory { initializer { create(container, createSavedStateHandle()) } })
}
