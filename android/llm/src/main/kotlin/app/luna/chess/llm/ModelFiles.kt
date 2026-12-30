package app.luna.chess.llm

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The model on disk: `<file>` once verified, `<file>.part` while it downloads, `<file>.verified` as the stamp that
 * saves re-hashing 5 GB at every launch. Nothing here deletes a finished model or a partial download except
 * [delete], [discardPartial] and a failed final hash. Plain JVM code; blocking.
 */
class ModelFiles(val directory: File, val spec: ModelSpec, private val alsoLookIn: List<File> = emptyList()) {
    val model: File get() = File(directory, spec.file)
    val partial: File get() = File(directory, spec.file + ".part")
    private val stamp: File get() = File(directory, spec.file + ".verified")

    fun partialBytes(): Long = if (partial.isFile) partial.length() else 0

    /** Installed and unchanged since its hash was checked. Cheap: reads the stamp only. */
    fun isVerified(): Boolean = model.isFile && model.length() == spec.sizeBytes && stamp.isFile &&
        runCatching { stamp.readText() }.getOrNull() == stampText()

    /**
     * Finds a model that is already on the phone, before anything is downloaded: the file itself, a finished
     * partial, or a copy under another name or in an older folder (matched by size, proven by SHA-256).
     */
    @Synchronized
    fun findExisting(onHash: (Long) -> Unit = {}): Boolean {
        if (isVerified()) return true
        if (model.isFile && model.length() == spec.sizeBytes && accept(model, onHash)) return true
        if (partial.isFile && partial.length() == spec.sizeBytes) {
            if (accept(partial, onHash)) return true
            partial.delete()
        }
        val others = (listOf(directory) + alsoLookIn).flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.isFile && it != model && it != partial && it.length() == spec.sizeBytes }
        return others.any { accept(it, onHash) }
    }

    /** Hashes [candidate] and, when it is the model, moves it into place. */
    private fun accept(candidate: File, onHash: (Long) -> Unit): Boolean {
        if (sha256(candidate, onHash) != spec.sha256) return false
        directory.mkdirs()
        if (candidate != model) Files.move(candidate.toPath(), model.toPath(), StandardCopyOption.REPLACE_EXISTING)
        stamp.writeText(stampText())
        return true
    }

    /** Verifies a completed partial download and installs it. A wrong hash removes it: those bytes are useless. */
    @Synchronized
    fun finish(onHash: (Long) -> Unit = {}) {
        if (partial.length() != spec.sizeBytes) throw IOException("The download is incomplete")
        if (!accept(partial, onHash)) {
            partial.delete()
            throw IOException("The downloaded file is damaged (its SHA-256 does not match). Start the download again.")
        }
    }

    /** Copies a file the user picked. It must be the Luna model; an unfinished download is left alone. */
    @Synchronized
    fun importFrom(input: InputStream, onBytes: (Long) -> Unit = {}) {
        directory.mkdirs()
        val copy = File(directory, spec.file + ".import")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            copy.outputStream().use { out ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > spec.sizeBytes) break
                    digest.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                    onBytes(total)
                }
                out.fd.sync()
            }
            if (total != spec.sizeBytes || digest.digest().toHex() != spec.sha256) throw IOException("That is not the Luna model file (${spec.file})")
            Files.move(copy.toPath(), model.toPath(), StandardCopyOption.REPLACE_EXISTING)
            stamp.writeText(stampText())
        } finally {
            copy.delete()
        }
    }

    /**
     * Hands the model, its stamp and a partial download over to [to] by renaming, so it needs no extra space.
     * What cannot be renamed, or is already there, stays where it is.
     */
    @Synchronized
    fun moveTo(to: ModelFiles) {
        if (!model.isFile && !partial.isFile) return
        to.directory.mkdirs()
        if (model.isFile && !to.model.exists() && model.renameTo(to.model)) stamp.renameTo(to.stamp)
        if (partial.isFile && !to.partial.exists() && !to.model.exists()) partial.renameTo(to.partial)
    }

    /** Frees the 5 GB of a second copy in [other], but only while the one here is proven good. */
    @Synchronized
    fun dropCopyIn(other: ModelFiles) { if (other.directory != directory && isVerified()) other.delete() }

    /** Full re-check, whatever the stamp says. */
    @Synchronized
    fun verify(onHash: (Long) -> Unit = {}): Boolean {
        stamp.delete()
        return model.isFile && model.length() == spec.sizeBytes && accept(model, onHash)
    }

    @Synchronized
    fun delete() { model.delete(); stamp.delete() }

    fun discardPartial() { partial.delete() }

    private fun stampText() = "${spec.sha256} ${model.length()} ${model.lastModified()}"

    companion object {
        private const val BUFFER = 1 shl 20

        fun sha256(file: File, onBytes: (Long) -> Unit = {}): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER)
            var total = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    total += n
                    onBytes(total)
                }
            }
            return digest.digest().toHex()
        }

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    }
}
