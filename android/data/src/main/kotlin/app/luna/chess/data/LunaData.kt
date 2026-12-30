package app.luna.chess.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.luna.chess.data.db.LunaDatabase
import app.luna.chess.data.store.AnalysisCacheSql
import app.luna.chess.data.store.AnalysisCacheStore
import app.luna.chess.data.store.CardsStore
import app.luna.chess.data.store.DailyStore
import app.luna.chess.data.store.GamesStore
import app.luna.chess.data.store.NarrationCache
import app.luna.chess.data.store.PrepStore
import app.luna.chess.data.store.ReviewsStore
import app.luna.chess.data.store.SettingsTable
import app.luna.chess.data.store.SqliteAnalysisCache
import app.luna.chess.data.store.SqliteCardsStore
import app.luna.chess.data.store.SqliteDailyStore
import app.luna.chess.data.store.SqliteGamesStore
import app.luna.chess.data.store.SqliteNarrationCache
import app.luna.chess.data.store.SqlitePrepStore
import app.luna.chess.data.store.SqliteReviewsStore
import app.luna.chess.data.store.SqliteSettingsTable
import app.luna.chess.data.store.StoredSettingsStore

/**
 * Every A9 store over one [LunaDatabase]. The database opens (and migrates) on first use, so touch these
 * off the main thread.
 */
class LunaData(context: Context, name: String? = LunaDatabase.NAME) {
    val database = LunaDatabase(context, name)
    private val db: SQLiteDatabase by lazy { database.writableDatabase }

    val games: GamesStore by lazy { SqliteGamesStore(db) }
    val reviews: ReviewsStore by lazy { SqliteReviewsStore(db) }
    val cards: CardsStore by lazy { SqliteCardsStore(db) }
    val daily: DailyStore by lazy { SqliteDailyStore(db, cards) }
    val analysisCache: AnalysisCacheStore by lazy { SqliteAnalysisCache(db, AnalysisCacheSql.PHONE_LIMIT) }
    val narrationCache: NarrationCache by lazy { NarrationCache(SqliteNarrationCache(db)) }
    val prep: PrepStore by lazy { SqlitePrepStore(db) }
    val settings: StoredSettingsStore by lazy { StoredSettingsStore(SqliteSettingsTable(db)) }

    /** The settings store without opening the database yet: the table is reached on the store's own IO dispatcher. */
    val lazySettings: StoredSettingsStore = StoredSettingsStore(object : SettingsTable {
        private val table by lazy { SqliteSettingsTable(db) }
        override fun read() = table.read()
        override fun save(values: Map<String, String>) = table.save(values)
    })

    fun close() = database.close()
}
