package app.luna.chess.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Properties

class EngineNetTest {
    private val props = Properties().apply {
        val path = System.getProperty("luna.stockfishProps") ?: "stockfish.properties"
        File(path).inputStream().use { load(it) }
    }

    @Test
    fun `constants match stockfish properties`() {
        assertEquals(props.getProperty("sf.commit"), EngineNet.SOURCE_COMMIT)
        assertEquals(props.getProperty("sf.versionId"), EngineNet.VERSION_ID)
        assertEquals(props.getProperty("net.file"), EngineNet.DEFAULT.fileName)
        assertEquals(props.getProperty("net.sha256"), EngineNet.DEFAULT.sha256)
        assertEquals(props.getProperty("net.size").toLong(), EngineNet.DEFAULT.sizeBytes)
        assertEquals("engine/nn-6abd563d6cfa.nnue", EngineNet.assetPath())
        val sha8 = props.getProperty("sf.gitSha")
        assertTrue(EngineNet.SOURCE_COMMIT.startsWith(sha8))
        assertEquals("Stockfish dev-${props.getProperty("sf.gitDate")}-$sha8", EngineNet.VERSION_ID)
    }

    @Test
    fun `net spec rejects a name that does not match the hash`() {
        val sha = "ab".repeat(32)
        assertThrows(IllegalArgumentException::class.java) { NetSpec("nn-000000000000.nnue", sha, 1) }
        assertThrows(IllegalArgumentException::class.java) { NetSpec("nn-ABABABABABAB.nnue", sha.uppercase(), 1) }
        assertThrows(IllegalArgumentException::class.java) { NetSpec("nn-abababababab.nnue", sha, 0) }
        NetSpec("nn-abababababab.nnue", sha, 1)
    }

    @Test
    fun `evalFile command is one absolute line`() {
        assertEquals(
            "setoption name EvalFile value /data/user/0/app.luna.chess/files/engine/nn-6abd563d6cfa.nnue",
            UciCommands.evalFile(File("/data/user/0/app.luna.chess/files/engine/nn-6abd563d6cfa.nnue")),
        )
        assertThrows(IllegalArgumentException::class.java) { UciCommands.evalFile(File("engine/nn.nnue")) }
        assertThrows(IllegalArgumentException::class.java) { UciCommands.evalFile(File("/tmp/x\nquit")) }
    }

    /** Spec 2.1: the host-testable half of :engine must not import android.*. */
    @Test
    fun `host half has no android imports`() {
        val dir = listOf(File("src/main/kotlin/app/luna/chess/engine"), File("engine/src/main/kotlin/app/luna/chess/engine"))
            .first { it.isDirectory }
        val files = dir.walkTopDown()
            .onEnter { it.name != "android" }
            .filter { it.isFile && it.name.endsWith(".kt") }
            .toList()
        assertTrue(files.size >= 12)
        assertTrue(files.any { it.parentFile.name == "uci" } && files.any { it.parentFile.name == "analysis" })
        for (f in files) {
            val bad = f.readLines().filter { it.trim().startsWith("import android") }
            assertTrue("${f.name} imports android.*: $bad", bad.isEmpty())
        }
    }
}
