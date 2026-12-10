package app.luna.chess.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.random.Random

class EngineInstallerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val bytes = Random(42).nextBytes(300_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private val net = NetSpec("nn-${sha.take(12)}.nnue", sha, bytes.size.toLong())

    private class CountingSource(override val label: String, private val data: ByteArray?) : NetSource {
        var opens = 0
        override fun open(net: NetSpec): InputStream? {
            opens++
            return data?.let { ByteArrayInputStream(it) }
        }
    }

    private fun engineDir() = File(tmp.root, "files/engine")
    private fun installer(vararg sources: NetSource, space: Long = Long.MAX_VALUE) =
        EngineInstaller(engineDir(), sources.toList(), net) { space }

    @Test
    fun `copies from the first source that has the net and verifies it`() {
        val missing = CountingSource("missing", null)
        val pack = CountingSource("asset-pack", bytes)
        val r = installer(missing, pack).install()
        r as InstallResult.Ready
        assertEquals("asset-pack", r.source)
        assertEquals(bytes.size.toLong(), r.copiedBytes)
        assertArrayEquals(bytes, r.file.readBytes())
        assertEquals(File(engineDir(), net.fileName), r.file)
        assertFalse(File(engineDir(), net.fileName + ".part").exists())
        assertEquals(1, missing.opens)
    }

    @Test
    fun `second launch uses the installed copy without opening sources`() {
        installer(CountingSource("asset-pack", bytes)).install()
        val pack = CountingSource("asset-pack", bytes)
        val r = installer(pack).install() as InstallResult.Ready
        assertEquals("installed", r.source)
        assertEquals(0L, r.copiedBytes)
        assertEquals(0, pack.opens)
    }

    @Test
    fun `a dev-pushed net without a stamp is hashed once and accepted`() {
        engineDir().mkdirs()
        File(engineDir(), net.fileName).writeBytes(bytes)
        val r = installer().install() as InstallResult.Ready
        assertEquals("installed", r.source)
        assertTrue(File(engineDir(), net.fileName + ".verified").isFile)
    }

    @Test
    fun `a tampered installed net is replaced from a source`() {
        installer(CountingSource("asset-pack", bytes)).install()
        val f = File(engineDir(), net.fileName)
        val bad = bytes.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
        f.writeBytes(bad)
        f.setLastModified(f.lastModified() + 5_000)
        val r = installer(CountingSource("asset-pack", bytes)).install() as InstallResult.Ready
        assertEquals("asset-pack", r.source)
        assertArrayEquals(bytes, f.readBytes())
    }

    @Test
    fun `corrupt or short sources are rejected and the next source is used`() {
        val corrupt = CountingSource("corrupt", bytes.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val short = CountingSource("short", bytes.copyOf(bytes.size - 1))
        val long = CountingSource("long", bytes + byteArrayOf(0))
        val good = CountingSource("good", bytes)
        val r = installer(corrupt, short, long, good).install() as InstallResult.Ready
        assertEquals("good", r.source)
    }

    @Test
    fun `nothing usable leaves no file under the real name`() {
        val corrupt = CountingSource("corrupt", bytes.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val failing = object : NetSource {
            override val label = "failing"
            override fun open(net: NetSpec): InputStream = throw IOException("pack not installed")
        }
        val r = installer(corrupt, failing, CountingSource("missing", null)).install()
        r as InstallResult.Missing
        assertEquals(3, r.tried.size)
        assertTrue(r.tried[0], r.tried[0].startsWith("corrupt: SHA-256"))
        assertEquals("failing: pack not installed", r.tried[1])
        assertEquals("missing: not present", r.tried[2])
        assertFalse(File(engineDir(), net.fileName).exists())
        assertFalse(File(engineDir(), net.fileName + ".part").exists())
    }

    @Test
    fun `a stale part file from a crash is removed`() {
        engineDir().mkdirs()
        File(engineDir(), net.fileName + ".part").writeBytes(ByteArray(10))
        val r = installer(CountingSource("missing", null)).install()
        assertTrue(r is InstallResult.Missing)
        assertFalse(File(engineDir(), net.fileName + ".part").exists())
    }

    @Test
    fun `reports no space before copying`() {
        val pack = CountingSource("asset-pack", bytes)
        val r = installer(pack, space = 1000).install()
        assertEquals(InstallResult.NoSpace(bytes.size.toLong(), 1000), r)
        assertEquals(0, pack.opens)
    }
}
