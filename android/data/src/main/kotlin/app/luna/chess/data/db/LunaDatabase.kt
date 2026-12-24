package app.luna.chess.data.db

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteProgram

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

/** Binds one typed value (1-based), the way bun:sqlite binds JavaScript values. */
fun SQLiteProgram.bindValue(at: Int, value: Any?) = when (value) {
    null -> bindNull(at)
    is String -> bindString(at, value)
    is Long -> bindLong(at, value)
    is Int -> bindLong(at, value.toLong())
    is Boolean -> bindLong(at, if (value) 1 else 0) // desktop Number(boolean)
    is Double -> bindDouble(at, value)
    is Float -> bindDouble(at, value.toDouble())
    else -> throw IllegalArgumentException("Cannot bind ${value::class.java.name}")
}

/** Runs one INSERT/UPDATE/DELETE with typed binds and returns the changed row count (desktop `.run().changes`). */
fun SQLiteDatabase.write(sql: String, vararg args: Any?): Int = compileStatement(sql).use { st ->
    args.forEachIndexed { i, a -> st.bindValue(i + 1, a) }
    st.executeUpdateDelete()
}

/**
 * A query with typed binds. `rawQuery` binds every argument as text, which breaks the desktop SQL (a text
 * `LIMIT`, or a window-function rank compared with text); the cursor factory binds on the [SQLiteQuery] instead,
 * so the desktop statements run unchanged.
 */
fun SQLiteDatabase.typedQuery(sql: String, args: Array<out Any?>): Cursor =
    rawQueryWithFactory({ _, driver, editTable, query ->
        args.forEachIndexed { i, a -> query.bindValue(i + 1, a) }
        SQLiteCursor(driver, editTable, query)
    }, sql, null, null)

/** Maps every row of a query. */
inline fun <T> SQLiteDatabase.queryRows(sql: String, args: Array<out Any?> = emptyArray(), map: (Row) -> T): List<T> =
    typedQuery(sql, args).use { c ->
        val row = CursorRow(c)
        val out = ArrayList<T>(c.count.coerceAtLeast(0))
        while (c.moveToNext()) out += map(row)
        out
    }

inline fun <T> SQLiteDatabase.queryRow(sql: String, args: Array<out Any?> = emptyArray(), map: (Row) -> T): T? =
    typedQuery(sql, args).use { c -> if (c.moveToFirst()) map(CursorRow(c)) else null }
