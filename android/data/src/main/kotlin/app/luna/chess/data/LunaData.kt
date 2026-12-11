package app.luna.chess.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.luna.chess.data.db.LunaDatabase
import app.luna.chess.data.store.AnalysisCacheStore
import app.luna.chess.data.store.CardsStore
import app.luna.chess.data.store.GamesStore
import app.luna.chess.data.store.NarrationCache
import app.luna.chess.data.store.ReviewsStore
import app.luna.chess.data.store.SqliteAnalysisCache
import app.luna.chess.data.store.SqliteCardsStore
import app.luna.chess.data.store.SqliteGamesStore
import app.luna.chess.data.store.SqliteNarrationCache
import app.luna.chess.data.store.SqliteReviewsStore
import app.luna.chess.data.store.SqliteSettingsTable
import app.luna.chess.data.store.StoredSettingsStore

/**
 * Every A9 store over one [LunaDatabase]. The database opens (and migrates) on first use, so touch these
 * off the main thread. The app stays on the fakes until integration I4–I6 binds these in `AppContainer`.
 */
class LunaData(context: Context, name: String? = LunaDatabase.NAME) {
    val database = LunaDatabase(context, name)
    private val db: SQLiteDatabase by lazy { database.writableDatabase }

    val games: GamesStore by lazy { SqliteGamesStore(db) }
    val reviews: ReviewsStore by lazy { SqliteReviewsStore(db) }
    val cards: CardsStore by lazy { SqliteCardsStore(db) }
    val analysisCache: AnalysisCacheStore by lazy { SqliteAnalysisCache(db) }
    val narrationCache: NarrationCache by lazy { NarrationCache(SqliteNarrationCache(db)) }
    val settings: StoredSettingsStore by lazy { StoredSettingsStore(SqliteSettingsTable(db)) }

    fun close() = database.close()
}
