package app.luna.chess

import android.app.Application
import app.luna.chess.di.AppContainer
import app.luna.chess.di.ChessBinding
import app.luna.chess.di.FakeAppContainer

class LunaApplication : Application() {
    /**
     * Chess rules come from `:coach` (I1). Engine, narrator and storage are still fakes; each later
     * integration milestone swaps one binding here. Set [ChessBinding.FAKE] to fall back to the fake rules.
     */
    val container: AppContainer by lazy { FakeAppContainer(chessBinding = ChessBinding.COACH) }
}
