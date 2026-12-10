package app.luna.chess

import android.app.Application
import app.luna.chess.di.AppContainer
import app.luna.chess.di.FakeAppContainer

class LunaApplication : Application() {
    /** Fake services for now; the native engine and narrator replace these behind the same interfaces. */
    val container: AppContainer by lazy { FakeAppContainer() }
}
