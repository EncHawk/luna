package app.luna.chess.llm

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.random.Random

/** The download against a real local HTTP server: resume, damage, finding what is already there. */
class ModelDownloaderTest {
    @get:Rule val temp = TemporaryFolder()
    private val payload = Random(7).nextBytes(3_000_000)
    private val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
    private val ranges: MutableList<String?> = Collections.synchronizedList(ArrayList())
    private lateinit var server: ServerSocket
    /** Bytes to send before dropping the connection, per request; null sends everything. */
    private val cuts = ArrayDeque<Int?>()
    @Volatile private var slow = false
    private var body = payload

    @Before fun start() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (true) { val s = try { server.accept() } catch (_: IOException) { break }; thread(isDaemon = true) { try { s.use(::serve) } catch (_: IOException) {} } }
        }
    }
    @After fun stop() = server.close()

    private fun serve(socket: Socket) {
        val lines = socket.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine()?.ifEmpty { null } }.toList() }
        val range = lines.firstOrNull { it.startsWith("Range:", true) }?.substringAfter(":")?.trim(); ranges += range
        val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        val out = socket.getOutputStream()
        val status = if (from > 0) "206 Partial Content\r\nContent-Range: bytes $from-${body.size - 1}/${body.size}" else "200 OK"
        out.write("HTTP/1.1 $status\r\nContent-Length: ${body.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
        val end = cuts.removeFirstOrNull()?.let { minOf(body.size, from + it) } ?: body.size
        var at = from
        while (at < end) { val n = minOf(65_536, end - at); out.write(body, at, n); out.flush(); at += n; if (slow) Thread.sleep(20) }
    }

    private fun files(dir: File = temp.root, also: List<File> = emptyList()) = ModelFiles(dir,
        ModelSpec("luna.gguf", "Luna", "Q4", "x", "http://127.0.0.1:${server.localPort}/luna", payload.size.toLong(), hash), also)
    private fun downloader(f: ModelFiles, space: Long = Long.MAX_VALUE / 2) = ModelDownloader(f, usableSpace = { space }, retryDelayMillis = { 1 })
    private suspend fun ModelDownloader.go() = run({}, {}, {})

    @Test fun downloadsVerifiesAndNeverDownloadsAgain() = runBlocking {
        val f = files(); downloader(f).go()
        assertArrayEquals(payload, f.model.readBytes()); assertTrue(f.isVerified()); assertFalse(f.partial.exists())
        downloader(files()).go()
        assertEquals("the second run finds the file", 1, ranges.size)
    }

    @Test fun droppedConnectionsResumeFromTheSameByte() = runBlocking {
        cuts += listOf(1_000_000, 500_000, null)
        val f = files(); downloader(f).go()
        assertTrue(f.isVerified())
        assertEquals(listOf(null, "bytes=1000000-", "bytes=1500000-"), ranges.toList())
    }

    @Test fun pausingKeepsThePartialForANewProcess() = runBlocking {
        slow = true
        val first = files()
        val job = launch { downloader(first).go() }
        while (first.partialBytes() < 300_000) delay(5)
        job.cancelAndJoin()
        val kept = first.partialBytes()
        assertTrue("kept $kept", kept in 300_000 until payload.size)
        slow = false
        val second = files(); downloader(second).go()
        assertEquals("bytes=$kept-", ranges.last()); assertTrue(second.isVerified())
    }

    @Test fun movesToAnotherFolderWithoutCopyingOrHashingAgain() = runBlocking {
        val own = files(temp.newFolder("own")); val shared = files(File(temp.root, "Documents/Luna"))
        downloader(own).go(); own.moveTo(shared)
        assertTrue(shared.isVerified()); assertFalse(own.model.exists())
        own.moveTo(shared); assertTrue("nothing to move is fine", shared.isVerified())
        own.model.writeBytes(ByteArray(3)); own.moveTo(shared)
        assertTrue("a model already there is kept", shared.isVerified())
    }

    @Test fun aSecondCopyGoesOnlyWhenTheFirstIsProvenGood() {
        val own = files(temp.newFolder("own")); val shared = files(temp.newFolder("shared"))
        own.model.writeBytes(payload); shared.model.writeBytes(ByteArray(payload.size))
        shared.findExisting(); shared.dropCopyIn(own); assertTrue("the other file is damaged", own.model.exists())
        shared.model.writeBytes(payload); shared.dropCopyIn(own); assertTrue("not checked yet", own.model.exists())
        assertTrue(shared.findExisting()); shared.dropCopyIn(own)
        assertFalse(own.model.exists()); assertTrue(shared.isVerified())
        shared.dropCopyIn(shared); assertTrue("never itself", shared.model.exists())
    }

    @Test fun movesAPartialDownloadThatThenContinues() = runBlocking {
        val own = files(temp.newFolder("own")); val shared = files(File(temp.root, "Documents/Luna"))
        own.partial.writeBytes(payload.copyOf(400_000)); own.moveTo(shared); downloader(shared).go()
        assertEquals(listOf<String?>("bytes=400000-"), ranges.toList()); assertTrue(shared.isVerified())
    }

    @Test fun findsACopyUnderAnotherNameOrFolderWithoutTheNetwork() = runBlocking {
        val old = temp.newFolder("old")
        File(old, "my model.bin").writeBytes(payload)
        val dir = temp.newFolder("models")
        File(dir, "wrong.gguf").writeBytes(ByteArray(payload.size))
        val f = files(dir, listOf(old)); downloader(f).go()
        assertTrue(f.isVerified()); assertTrue(ranges.isEmpty())
        assertTrue("other files are left alone", File(dir, "wrong.gguf").exists())
    }

    @Test fun aFinishedPartialIsUsedAsItIs() = runBlocking {
        val f = files(); f.partial.writeBytes(payload); downloader(f).go()
        assertTrue(f.isVerified()); assertTrue(ranges.isEmpty())
    }

    @Test fun aDamagedDownloadIsRejectedAndRemoved() {
        body = payload.copyOf().also { it[5] = (it[5] + 1).toByte() }
        val f = files()
        val e = assertThrows(IOException::class.java) { runBlocking { downloader(f).go() } }
        assertTrue(e.message!!.contains("damaged")); assertFalse(f.model.exists()); assertFalse(f.partial.exists())
    }

    @Test fun aDifferentFileOrTooLittleSpaceStopsBeforeWriting() {
        body = payload.copyOf(1000)
        val f = files()
        assertThrows(DownloadException::class.java) { runBlocking { downloader(f).go() } }
        assertThrows(DownloadException::class.java) { runBlocking { downloader(f, space = 1000).go() } }
        assertEquals(0L, f.partialBytes())
    }

    @Test fun importTakesOnlyTheRealModelAndDeletingKeepsOtherFiles() {
        val f = files()
        assertThrows(IOException::class.java) { f.importFrom(ByteArray(payload.size).inputStream()) }
        assertThrows(IOException::class.java) { f.importFrom("no".byteInputStream()) }
        f.importFrom(payload.inputStream()); assertTrue(f.isVerified())
        f.model.setLastModified(1_000_000); assertFalse("a touched file is checked again", f.isVerified()); assertTrue(f.verify()); assertTrue(f.isVerified())
        f.delete(); assertFalse(f.isVerified())
    }
}
