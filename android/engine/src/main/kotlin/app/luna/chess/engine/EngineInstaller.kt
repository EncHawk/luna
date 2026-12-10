package app.luna.chess.engine

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Somewhere the net can be read from, for example the install-time asset pack. */
interface NetSource {
    /** Short label for logs and diagnostics. */
    val label: String

    /** Opens [net], or returns null when this source does not have it. */
    fun open(net: NetSpec): InputStream?
}

sealed interface InstallResult {
    /** The verified net is at [file]. [source] is `installed` when nothing had to be copied. */
    data class Ready(val file: File, val source: String, val copiedBytes: Long) : InstallResult

    /** No source had the net. [tried] lists the sources and why each was rejected. */
    data class Missing(val tried: List<String>) : InstallResult

    /** Not enough free space in the engine directory for the copy. */
    data class NoSpace(val neededBytes: Long, val usableBytes: Long) : InstallResult
}

/**
 * Puts the Stockfish net into [engineDir] (`filesDir/engine` on the phone) and verifies it (spec 2.2 item 6).
 *
 * Order: an already installed copy, then each of [sources] in turn. A copy is streamed to `<net>.part`
 * while hashing, checked against the full SHA-256 and the size, synced, and renamed atomically, so a
 * crash never leaves a half-written net under the real name. A stamp file records the verified size and
 * mtime so later launches skip re-hashing 138 MB; any change to the file triggers a full re-check.
 *
 * Plain JVM code (no android.*), so it is unit-tested on the host. Blocking: call it off the main thread.
 */
class EngineInstaller(
    private val engineDir: File,
    private val sources: List<NetSource>,
    private val net: NetSpec = EngineNet.DEFAULT,
    private val usableSpace: (File) -> Long = { it.usableSpace },
) {
    val netFile: File get() = File(engineDir, net.fileName)
    private val partFile: File get() = File(engineDir, net.fileName + ".part")
    private val stampFile: File get() = File(engineDir, net.fileName + ".verified")

    @Synchronized
    fun install(): InstallResult {
        if (!engineDir.isDirectory && !engineDir.mkdirs()) throw IOException("cannot create $engineDir")
        partFile.delete()

        val tried = mutableListOf<String>()
        if (netFile.isFile) {
            if (stampMatches() || verifyFile(netFile)) {
                writeStamp()
                return InstallResult.Ready(netFile, "installed", 0)
            }
            tried += "installed: hash mismatch, replaced"
            netFile.delete()
            stampFile.delete()
        }

        val usable = usableSpace(engineDir)
        if (usable < net.sizeBytes) return InstallResult.NoSpace(net.sizeBytes, usable)

        for (source in sources) {
            val input = try {
                source.open(net)
            } catch (e: IOException) {
                tried += "${source.label}: ${e.message ?: e.javaClass.simpleName}"
                continue
            }
            if (input == null) {
                tried += "${source.label}: not present"
                continue
            }
            val problem = try {
                input.use { copyVerified(it) }
            } catch (e: IOException) {
                "${e.message ?: e.javaClass.simpleName}"
            }
            if (problem == null) {
                Files.move(partFile.toPath(), netFile.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING)
                writeStamp()
                return InstallResult.Ready(netFile, source.label, net.sizeBytes)
            }
            partFile.delete()
            tried += "${source.label}: $problem"
        }
        return InstallResult.Missing(tried)
    }

    /** Streams [input] into the .part file; returns null when size and SHA-256 match, else the reason. */
    private fun copyVerified(input: InputStream): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        FileOutputStream(partFile).use { out ->
            val buf = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > net.sizeBytes) return "larger than ${net.sizeBytes} bytes"
                digest.update(buf, 0, n)
                out.write(buf, 0, n)
            }
            out.flush()
            out.fd.sync()
        }
        if (total != net.sizeBytes) return "size $total, expected ${net.sizeBytes}"
        val got = digest.digest().toHex()
        return if (got == net.sha256) null else "SHA-256 $got, expected ${net.sha256}"
    }

    private fun verifyFile(file: File): Boolean {
        if (file.length() != net.sizeBytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(BUFFER)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().toHex() == net.sha256
    }

    private fun stampText(): String = "${net.sha256} ${netFile.length()} ${netFile.lastModified()}"

    private fun stampMatches(): Boolean =
        stampFile.isFile && netFile.length() == net.sizeBytes && stampFile.readText() == stampText()

    private fun writeStamp() = stampFile.writeText(stampText())

    private companion object {
        const val BUFFER = 1 shl 16
        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
