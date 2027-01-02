package app.luna.chess.data.db

/**
 * The statements of a SQL script, in order. `SQLiteDatabase.execSQL` runs one statement, while the desktop
 * `db.exec` runs a whole file, so the verbatim migration files are split here. Semicolons inside quotes,
 * `--` line comments and block comments do not end a statement; comments and blank pieces are dropped.
 */
object SqlScript {
    fun statements(sql: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            when {
                c == '\'' || c == '"' || c == '`' -> {
                    val end = closingQuote(sql, i, c)
                    current.append(sql, i, end); i = end
                }
                c == '[' -> {
                    val end = sql.indexOf(']', i).let { if (it < 0) sql.length else it + 1 }
                    current.append(sql, i, end); i = end
                }
                c == '-' && sql.startsWith("--", i) -> {
                    i = sql.indexOf('\n', i).let { if (it < 0) sql.length else it }
                }
                c == '/' && sql.startsWith("/*", i) -> {
                    i = sql.indexOf("*/", i + 2).let { if (it < 0) sql.length else it + 2 }
                    current.append(' ')
                }
                c == ';' -> {
                    current.toString().trim().takeIf { it.isNotEmpty() }?.let(out::add)
                    current.setLength(0); i++
                }
                else -> { current.append(c); i++ }
            }
        }
        current.toString().trim().takeIf { it.isNotEmpty() }?.let(out::add)
        return out
    }

    /** Index just past the closing quote; a doubled quote is an escaped quote, as in SQL. */
    private fun closingQuote(sql: String, start: Int, quote: Char): Int {
        var i = start + 1
        while (i < sql.length) {
            if (sql[i] == quote) {
                if (i + 1 < sql.length && sql[i + 1] == quote) { i += 2; continue }
                return i + 1
            }
            i++
        }
        return sql.length
    }
}

/** A desktop migration file and the `meta.schema_version` it upgrades from (null: creates `meta`). */
data class Migration(val asset: String, val fromVersion: String?, val toVersion: String)

/** A phone-only migration, tracked by `meta.phone_schema_version` (absent = 0). */
data class PhoneMigration(val asset: String, val version: Int)

class UnsupportedSchemaException(version: String?) : IllegalStateException("Unsupported database schema version: $version")

/** Port of `server/db/index.ts` `openDatabase`: which files run, in which order, and what is rejected. */
object Migrations {
    const val DIR = "migrations"

    /** server/db/migrations, applied verbatim. The numbering has gaps on the desktop too (001, 005, 007, 009, 010, 011). */
    val DESKTOP = listOf(
        Migration("$DIR/001_init.sql", null, "1"),
        Migration("$DIR/005_review.sql", "1", "2"),
        Migration("$DIR/007_deck.sql", "2", "3"),
        Migration("$DIR/009_settings.sql", "3", "4"),
        Migration("$DIR/010_opening_prep.sql", "4", "5"),
        Migration("$DIR/011_prep_studio.sql", "5", "6"),
    )

    /** Versions the desktop accepts on open; anything else is refused rather than guessed at. */
    val SUPPORTED = setOf("1", "2", "3", "4", "5", "6")
    val LATEST = DESKTOP.last().toVersion

    val PHONE = listOf(PhoneMigration("$DIR/phone/001_narration_cache.sql", 1), PhoneMigration("$DIR/phone/002_daily.sql", 2))
    val PHONE_LATEST = PHONE.last().version

    const val HAS_META = "SELECT name FROM sqlite_master WHERE type='table' AND name='meta'"
    const val SCHEMA_VERSION = "SELECT value FROM meta WHERE key='schema_version'"
    const val PHONE_VERSION = "SELECT value FROM meta WHERE key='phone_schema_version'"

    /** The desktop files still to run for a database in this state (empty when it is current). */
    fun plan(hasMeta: Boolean, version: String?): List<Migration> {
        if (!hasMeta) return DESKTOP
        if (version !in SUPPORTED) throw UnsupportedSchemaException(version)
        return DESKTOP.dropWhile { it.fromVersion != version }
    }

    fun phonePlan(phoneVersion: String?): List<PhoneMigration> {
        val current = phoneVersion?.toIntOrNull() ?: 0
        if (phoneVersion != null && (current < 0 || current > PHONE_LATEST)) throw UnsupportedSchemaException("phone $phoneVersion")
        return PHONE.filter { it.version > current }
    }
}

/** The SQL a migration needs; [AndroidSql] runs it on a device, host tests script it. */
interface SqlExecutor {
    fun exec(sql: String)
    /** First column of the first row, or null when there is no row. */
    fun queryString(sql: String): String?
    fun <T> transaction(block: () -> T): T
}

/**
 * Brings a database to the latest schema inside one transaction, re-reading `meta.schema_version` before
 * each step exactly as the desktop does. Running it again on a current database changes nothing.
 */
class Migrator(private val sql: SqlExecutor, private val readAsset: (String) -> String) {
    /** The files applied by the last [migrate] call, in order (for diagnostics and tests). */
    var applied: List<String> = emptyList()
        private set

    fun migrate() {
        val ran = ArrayList<String>()
        sql.transaction {
            val hasMeta = sql.queryString(Migrations.HAS_META) != null
            if (!hasMeta) run(Migrations.DESKTOP.first().asset, ran)
            else Migrations.plan(true, sql.queryString(Migrations.SCHEMA_VERSION)) // throws on an unknown version
            for (step in Migrations.DESKTOP.drop(1)) {
                if (sql.queryString(Migrations.SCHEMA_VERSION) == step.fromVersion) run(step.asset, ran)
            }
            for (step in Migrations.phonePlan(sql.queryString(Migrations.PHONE_VERSION))) run(step.asset, ran)
        }
        applied = ran
    }

    private fun run(asset: String, ran: MutableList<String>) {
        for (statement in SqlScript.statements(readAsset(asset))) sql.exec(statement)
        ran += asset
    }
}
