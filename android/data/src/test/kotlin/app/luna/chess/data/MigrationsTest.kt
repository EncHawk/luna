package app.luna.chess.data

import app.luna.chess.data.db.Migrations
import app.luna.chess.data.db.Migrator
import app.luna.chess.data.db.SqlExecutor
import app.luna.chess.data.db.SqlScript
import app.luna.chess.data.db.UnsupportedSchemaException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

internal val assetsDir = File(System.getProperty("luna.data.assets") ?: "src/main/assets")
internal fun asset(path: String) = File(assetsDir, path).readText(Charsets.UTF_8)

/**
 * Plays the part of SQLite for the migration runner: it tracks the `meta` rows the verbatim files write
 * and answers the runner's three queries, so ordering and idempotency are checked without a database.
 */
private class ScriptedSql(var metaRows: MutableMap<String, String>? = null) : SqlExecutor {
    val executed = ArrayList<String>()
    var transactions = 0
    private val setVersion = Regex("""UPDATE meta SET value\s*=\s*'(\d+)' WHERE key\s*=\s*'schema_version'""")
    private val insertMeta = Regex("""INSERT (?:OR REPLACE )?INTO meta VALUES \('(\w+)', '(\d+)'\)""")

    override fun exec(sql: String) {
        executed += sql
        when {
            sql.startsWith("CREATE TABLE meta") -> metaRows = LinkedHashMap()
            setVersion.matches(sql) -> metaRows!!["schema_version"] = setVersion.find(sql)!!.groupValues[1]
            insertMeta.matches(sql) -> insertMeta.find(sql)!!.groupValues.let { metaRows!![it[1]] = it[2] }
        }
    }

    override fun queryString(sql: String): String? = when (sql) {
        Migrations.HAS_META -> metaRows?.let { "meta" }
        Migrations.SCHEMA_VERSION -> metaRows?.get("schema_version")
        Migrations.PHONE_VERSION -> metaRows?.get("phone_schema_version")
        else -> error("Unexpected query $sql")
    }

    override fun <T> transaction(block: () -> T): T { transactions++; return block() }
}

class MigrationsTest {
    private val desktop = File(System.getProperty("luna.desktop.migrations") ?: "../../server/db/migrations")

    @Test fun desktopMigrationsAreCopiedVerbatim() {
        val names = desktop.listFiles { f -> f.name.endsWith(".sql") }!!.map { it.name }.sorted()
        assertEquals("every desktop file is shipped, in order", names, Migrations.DESKTOP.map { it.asset.substringAfterLast('/') })
        for (name in names) {
            assertArrayEquals("$name is byte-identical", File(desktop, name).readBytes(), File(assetsDir, "migrations/$name").readBytes())
        }
    }

    @Test fun planFollowsTheDesktopRunner() {
        assertEquals(Migrations.DESKTOP, Migrations.plan(hasMeta = false, version = null))
        assertEquals(listOf("005_review.sql", "007_deck.sql", "009_settings.sql", "010_opening_prep.sql", "011_prep_studio.sql"), Migrations.plan(true, "1").map { it.asset.substringAfterLast('/') })
        assertEquals(listOf("009_settings.sql", "010_opening_prep.sql", "011_prep_studio.sql"), Migrations.plan(true, "3").map { it.asset.substringAfterLast('/') })
        assertTrue(Migrations.plan(true, "6").isEmpty())
        for (bad in listOf(null, "0", "7", "4.0", "")) {
            try { Migrations.plan(true, bad); fail("version $bad is refused") } catch (_: UnsupportedSchemaException) {}
        }
        assertEquals("6", Migrations.LATEST)
        assertEquals(Migrations.PHONE, Migrations.phonePlan(null))
        assertEquals(listOf("migrations/phone/002_daily.sql"), Migrations.phonePlan("1").map { it.asset })
        assertTrue(Migrations.phonePlan("2").isEmpty())
        try { Migrations.phonePlan("9"); fail("a newer phone schema is refused") } catch (_: UnsupportedSchemaException) {}
    }

    @Test fun freshDatabaseRunsEveryFileOnceAndIsIdempotent() {
        val sql = ScriptedSql()
        val migrator = Migrator(sql, ::asset)
        migrator.migrate()
        assertEquals(Migrations.DESKTOP.map { it.asset } + Migrations.PHONE.map { it.asset }, migrator.applied)
        assertEquals("6", sql.metaRows!!["schema_version"])
        assertEquals("2", sql.metaRows!!["phone_schema_version"])
        val expected = migrator.applied.sumOf { SqlScript.statements(asset(it)).size }
        assertEquals(expected, sql.executed.size)
        assertEquals("one transaction", 1, sql.transactions)

        sql.executed.clear()
        migrator.migrate()
        assertTrue("a second open changes nothing", migrator.applied.isEmpty())
        assertTrue(sql.executed.isEmpty())
    }

    @Test fun partlyMigratedDatabaseContinuesFromItsVersion() {
        val sql = ScriptedSql(linkedMapOf("schema_version" to "2"))
        val migrator = Migrator(sql, ::asset)
        migrator.migrate()
        assertEquals(listOf("migrations/007_deck.sql", "migrations/009_settings.sql", "migrations/010_opening_prep.sql", "migrations/011_prep_studio.sql", "migrations/phone/001_narration_cache.sql", "migrations/phone/002_daily.sql"), migrator.applied)
        assertEquals("6", sql.metaRows!!["schema_version"])
    }

    @Test fun desktopDatabaseOnlyGainsThePhoneTable() {
        val sql = ScriptedSql(linkedMapOf("schema_version" to "6"))
        Migrator(sql, ::asset).also { it.migrate() }.let { assertEquals(Migrations.PHONE.map { p -> p.asset }, it.applied) }
        assertEquals("the desktop version is untouched", "6", sql.metaRows!!["schema_version"])
    }

    @Test fun unknownVersionIsRefusedBeforeAnyChange() {
        val sql = ScriptedSql(linkedMapOf("schema_version" to "7"))
        try { Migrator(sql, ::asset).migrate(); fail("refused") } catch (e: UnsupportedSchemaException) {
            assertEquals("Unsupported database schema version: 7", e.message)
        }
        assertTrue(sql.executed.isEmpty())
    }

    @Test fun scriptsSplitIntoSingleStatements() {
        val counts = mapOf("001_init.sql" to 5, "005_review.sql" to 4, "007_deck.sql" to 6, "009_settings.sql" to 2, "phone/001_narration_cache.sql" to 3)
        for ((file, n) in counts) {
            val statements = SqlScript.statements(asset("migrations/$file"))
            assertEquals(file, n, statements.size)
            assertTrue(statements.none { it.contains(';') || it.startsWith("--") || it.isBlank() })
        }
        assertEquals(
            listOf("INSERT INTO t VALUES ('a;b', \"c;d\")", "SELECT 'it''s; fine'", "SELECT 2"),
            SqlScript.statements("INSERT INTO t VALUES ('a;b', \"c;d\");\n-- a comment; with a semicolon\nSELECT 'it''s; fine'; /* x; y */ SELECT 2;;  "),
        )
    }
}

/** Column lists from the migrations, so every INSERT's placeholder count can be checked against its table. */
internal object Schema {
    private val createTable = Regex("""CREATE TABLE (?:IF NOT EXISTS )?(\w+) \((.*?)\);""", RegexOption.DOT_MATCHES_ALL)

    val columns: Map<String, List<String>> by lazy {
        val all = (Migrations.DESKTOP.map { it.asset } + Migrations.PHONE.map { it.asset }).joinToString("\n") { asset(it) }
        createTable.findAll(all).associate { m ->
            m.groupValues[1] to topLevel(m.groupValues[2]).map { it.trim() }
                .filterNot { it.startsWith("UNIQUE") || it.startsWith("PRIMARY KEY") || it.startsWith("FOREIGN KEY") }
                .map { it.substringBefore(' ') }
        }
    }

    private fun topLevel(body: String): List<String> {
        val out = ArrayList<String>(); var depth = 0; val cur = StringBuilder()
        for (c in body) {
            when (c) { '(' -> depth++; ')' -> depth-- }
            if (c == ',' && depth == 0) { out += cur.toString(); cur.setLength(0) } else cur.append(c)
        }
        if (cur.isNotBlank()) out += cur.toString()
        return out
    }
}
