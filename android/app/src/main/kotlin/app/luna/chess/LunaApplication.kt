package app.luna.chess

import android.app.Application
import android.content.ComponentCallbacks2
import app.luna.chess.di.AppContainer
import app.luna.chess.llm.LunaModelStore
import app.luna.chess.llm.ModelStoreOwner
import app.luna.chess.services.LocalContainer
import app.luna.chess.services.LocalDaily
import app.luna.chess.services.cloud.CloudConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class LunaApplication : Application(), ModelStoreOwner {
    /** Long-lived work that outlives screens: Stockfish, reviews, Luna and the model file. */
    internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Apart from the container, so the download service needs nothing else after Android restarts the process. */
    override val lunaModelStore: LunaModelStore by lazy { LunaModelStore(this, appScope) }

    private val services = lazy { LocalContainer(this, appScope, lunaModelStore, CloudConfig.ofThisBuild()) }
    val container: AppContainer get() = services.value
    /** For its background job, which may be all that this process was started for. */
    internal val daily: LocalDaily get() = services.value.daily

    /** Short of memory: Luna is by far the largest thing to give back. Merely leaving the screen does not count. */
    @Suppress("DEPRECATION") // Android 14 stopped sending RUNNING_CRITICAL; older versions still do.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val short = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (short && services.isInitialized()) appScope.launch { container.luna.sleep() }
    }
}
