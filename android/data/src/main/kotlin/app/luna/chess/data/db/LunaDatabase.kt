package app.luna.chess.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The one Luna database (SPEC-ANDROID 2.1: platform SQLiteOpenHelper, no Room). The schema is not tracked
 * with the helper's version number: like the desktop, [Migrator] reads `meta.schema_version` on every open
 * and applies the verbatim desktop files, then the phone-only files, in one transaction.
 *
 * Open it off the main thread. [name] null gives an in-memory database (device tests).
 */
class LunaDatabase(context: Context, name: String? = NAME) :
    SQLiteOpenHelper(context.applicationContext, name, null, HELPER_VERSION) {

    private val assets = context.applicationContext.assets

    /** Files the last open applied (empty when the schema was already current). */
    @Volatile var lastApplied: List<String> = emptyList()
        private set

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true) // desktop: PRAGMA foreign_keys = ON
    }

    override fun onCreate(db: SQLiteDatabase) = Unit

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun onOpen(db: SQLiteDatabase) {
        if (db.isReadOnly) return
        val migrator = Migrator(AndroidSql(db)) { path -> assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) } }
        migrator.migrate()
        lastApplied = migrator.applied
    }

    companion object {
        const val NAME = "luna.db"
        /** Fixed: schema changes go through migration files, never through the helper's onUpgrade. */
        const val HELPER_VERSION = 1
    }
}

/** [SqlExecutor] on an Android database. */
class AndroidSql(private val db: SQLiteDatabase) : SqlExecutor {
    override fun exec(sql: String) = db.execSQL(sql)

    override fun queryString(sql: String): String? = db.rawQuery(sql, null).use { c ->
        if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
    }

    override fun <T> transaction(block: () -> T): T = db.inTransaction(block)
}

/** Runs [block] in a transaction that commits only if it returns normally (desktop `db.transaction`). */
inline fun <T> SQLiteDatabase.inTransaction(block: () -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally {
        endTransaction()
    }
}

/**
 * Runs one INSERT/UPDATE/DELETE with typed binds and returns the changed row count (desktop `.run().changes`).
 * Queries go through [queryRows], whose arguments are strings: the SQL wraps numeric ones in `CAST(? AS INTEGER)`.
 */
fun SQLiteDatabase.write(sql: String, vararg args: Any?): Int = compileStatement(sql).use { st ->
    args.forEachIndexed { i, a ->
        val at = i + 1
        when (a) {
            null -> st.bindNull(at)
            is String -> st.bindString(at, a)
            is Long -> st.bindLong(at, a)
            is Int -> st.bindLong(at, a.toLong())
            is Boolean -> st.bindLong(at, if (a) 1 else 0)
            is Double -> st.bindDouble(at, a)
            is Float -> st.bindDouble(at, a.toDouble())
            else -> throw IllegalArgumentException("Cannot bind ${a::class.java.name}")
        }
    }
    st.executeUpdateDelete()
}

/** Maps every row of a query. */
inline fun <T> SQLiteDatabase.queryRows(sql: String, args: Array<String?> = emptyArray(), map: (Row) -> T): List<T> =
    rawQuery(sql, args).use { c ->
        val row = CursorRow(c)
        val out = ArrayList<T>(c.count.coerceAtLeast(0))
        while (c.moveToNext()) out += map(row)
        out
    }

inline fun <T> SQLiteDatabase.queryRow(sql: String, args: Array<String?> = emptyArray(), map: (Row) -> T): T? =
    rawQuery(sql, args).use { c -> if (c.moveToFirst()) map(CursorRow(c)) else null }
