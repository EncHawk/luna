package app.luna.chess.engine.maia

import app.luna.chess.coach.LunaError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.random.Random

/** Maia as an opponent. [open] gives the gzipped network for a rating; the last one used stays loaded (about 2.5 MB). */
class MaiaPlayer(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val random: Random = Random.Default,
    private val open: (rating: Int) -> InputStream,
) {
    private val lock = Mutex()
    private var loaded: Pair<Int, MaiaNet>? = null

    /** The UCI move Maia plays after [fens] (oldest first, the position to move in last); null when the game is over. */
    suspend fun move(fens: List<String>, rating: Int): String? = withContext(dispatcher) {
        val net = lock.withLock {
            loaded?.takeIf { it.first == rating }?.second ?: try {
                MaiaNet.load(open(rating)).also { loaded = rating to it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw LunaError("engine_unavailable", "Maia $rating could not be loaded. Reinstall the app.")
            }
        }
        choose(net.policy(fens), fens.last(), random)
    }

    companion object {
        /**
         * Maia plays its most likely move. In the first moves it picks among the popular ones by how often people
         * play them, or every game would be the same.
         */
        internal fun choose(policy: List<Pair<String, Float>>, fen: String, random: Random): String? {
            val best = policy.firstOrNull() ?: return null
            if ((fen.split(' ').getOrNull(5)?.toIntOrNull() ?: 99) > OPENING_MOVES) return best.first
            val popular = policy.filter { it.second >= POPULAR }.ifEmpty { listOf(best) }
            var roll = random.nextFloat() * popular.sumOf { it.second.toDouble() }.toFloat()
            for ((move, share) in popular) { roll -= share; if (roll <= 0) return move }
            return popular.last().first
        }

        private const val OPENING_MOVES = 6
        private const val POPULAR = 0.08f
    }
}
