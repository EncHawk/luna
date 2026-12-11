package app.luna.chess.data.db

import android.database.Cursor

/** One result row by column name. Row mappers take this, so host tests can map plain maps. */
interface Row {
    fun string(column: String): String
    fun stringOrNull(column: String): String?
    fun long(column: String): Long
    fun longOrNull(column: String): Long?
    fun double(column: String): Double
    fun doubleOrNull(column: String): Double?
    fun int(column: String): Int = long(column).toInt()
    fun intOrNull(column: String): Int? = longOrNull(column)?.toInt()
}

/** Host-side [Row] over a column map; SQLite's dynamic typing is mirrored with lenient number reads. */
class MapRow(private val values: Map<String, Any?>) : Row {
    private fun raw(column: String): Any? {
        require(column in values) { "No column '$column'" }
        return values[column]
    }
    override fun string(column: String) = stringOrNull(column) ?: throw IllegalStateException("Column '$column' is NULL")
    override fun stringOrNull(column: String) = raw(column)?.toString()
    override fun long(column: String) = longOrNull(column) ?: throw IllegalStateException("Column '$column' is NULL")
    override fun longOrNull(column: String) = (raw(column) as? Number)?.toLong() ?: raw(column)?.toString()?.toLongOrNull()
    override fun double(column: String) = doubleOrNull(column) ?: throw IllegalStateException("Column '$column' is NULL")
    override fun doubleOrNull(column: String) = (raw(column) as? Number)?.toDouble() ?: raw(column)?.toString()?.toDoubleOrNull()
}

/** The current row of an Android [Cursor]. */
class CursorRow(private val cursor: Cursor) : Row {
    private fun index(column: String) = cursor.getColumnIndexOrThrow(column)
    override fun string(column: String) = stringOrNull(column) ?: throw IllegalStateException("Column '$column' is NULL")
    override fun stringOrNull(column: String): String? = index(column).let { if (cursor.isNull(it)) null else cursor.getString(it) }
    override fun long(column: String) = longOrNull(column) ?: throw IllegalStateException("Column '$column' is NULL")
    override fun longOrNull(column: String): Long? = index(column).let { if (cursor.isNull(it)) null else cursor.getLong(it) }
    override fun double(column: String) = doubleOrNull(column) ?: throw IllegalStateException("Column '$column' is NULL")
    override fun doubleOrNull(column: String): Double? = index(column).let { if (cursor.isNull(it)) null else cursor.getDouble(it) }
}
