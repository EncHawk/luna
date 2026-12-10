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
import app.luna.chess.core.Narrator
import app.luna.chess.core.ReviewRepository
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.SocraticCoach
import app.luna.chess.core.fake.FakeLuna

/**
 * Service locator for the domain interfaces. Today every service is a fake from :core; later workers swap
 * in the NDK Stockfish engine and the JNI llama.cpp narrator here without touching any screen.
 */
interface AppContainer {
    val chess: ChessGame
    val engine: EngineAnalysis
    val narrator: Narrator
    val reviews: ReviewRepository
    val deck: DeckRepository
    val settings: SettingsStore
    val socratic: SocraticCoach
}

class FakeAppContainer(private val luna: FakeLuna = FakeLuna()) : AppContainer {
    override val chess: ChessGame get() = luna.chess
    override val engine: EngineAnalysis get() = luna.engine
    override val narrator: Narrator get() = luna.narrator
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
