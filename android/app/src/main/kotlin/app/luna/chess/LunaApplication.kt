package app.luna.chess

import android.app.Application
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.EngineBinding
import app.luna.chess.di.FakeAppContainer
import app.luna.chess.engine.android.StockfishExecutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class LunaApplication : Application() {
    /** Long-lived work that outlives screens: the Stockfish pool and its startup. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Chess rules come from `:coach` (I1) and the engine from `:engine` (I2: Stockfish starts in the background on
     * first use; on a CPU without `asimddp` it reports offline with the reason). Narrator and storage are still
     * fakes. Set [ChessBinding.FAKE] or [EngineBinding.FAKE] to fall back to the fakes.
     */
    val container: AppContainer by lazy {
        FakeAppContainer(
            chessBinding = ChessBinding.COACH,
            engineBinding = EngineBinding.STOCKFISH,
            stockfish = { StockfishExecutable.service(this, appScope) },
        )
    }
}
