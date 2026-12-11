package app.luna.chess.llm

/**
 * Turns token pieces (raw UTF-8 bytes that may end in the middle of a character) into complete text.
 * An incomplete trailing sequence is held back until the next piece completes it. Malformed bytes become
 * U+FFFD, like the desktop's streaming TextDecoder. Not thread-safe: one instance per generation.
 */
class Utf8Assembler {
    private var pending = ByteArray(0)

    /** Returns the text that is complete after adding [piece] (possibly empty). */
    fun push(piece: ByteArray): String {
        val buf = if (pending.isEmpty()) piece else pending + piece
        val cut = completeLength(buf)
        pending = if (cut == buf.size) EMPTY else buf.copyOfRange(cut, buf.size)
        return if (cut == 0) "" else String(buf, 0, cut, Charsets.UTF_8)
    }

    /** End of stream: whatever is still held is malformed and is emitted as U+FFFD. */
    fun flush(): String {
        val rest = pending
        pending = EMPTY
        return if (rest.isEmpty()) "" else String(rest, Charsets.UTF_8)
    }

    /** True while bytes are held back. */
    val hasPending: Boolean get() = pending.isNotEmpty()

    companion object {
        private val EMPTY = ByteArray(0)

        /**
         * Length of the prefix of [buf] that ends on a character boundary: drops a trailing lead byte plus
         * continuation bytes only when they form the start of a valid but unfinished sequence.
         */
        internal fun completeLength(buf: ByteArray): Int {
            val n = buf.size
            var i = n - 1
            var continuation = 0
            // Walk back over at most 3 continuation bytes (10xxxxxx) to the lead byte.
            while (i >= 0 && continuation < 3 && (buf[i].toInt() and 0xC0) == 0x80) {
                i--
                continuation++
            }
            if (i < 0) return n // only continuation bytes: malformed, let the decoder replace them
            val need = sequenceLength(buf[i].toInt() and 0xFF)
            return if (need > 1 && continuation < need - 1) i else n
        }

        /** Bytes in the sequence started by [lead]; 1 for ASCII and for bytes that cannot start a sequence. */
        private fun sequenceLength(lead: Int): Int = when {
            lead < 0x80 -> 1
            lead in 0xC2..0xDF -> 2
            lead in 0xE0..0xEF -> 3
            lead in 0xF0..0xF4 -> 4
            else -> 1 // 0x80..0xC1, 0xF5..0xFF: invalid lead
        }
    }
}
