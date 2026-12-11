package app.luna.chess.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Utf8AssemblerTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test fun asciiPassesThrough() {
        val a = Utf8Assembler()
        assertEquals("Hello", a.push("Hello".toByteArray()))
        assertEquals(" world", a.push(" world".toByteArray()))
        assertFalse(a.hasPending)
    }

    @Test fun twoByteCharacterSplitAcrossPieces() {
        val a = Utf8Assembler() // é = C3 A9
        assertEquals("caf", a.push(bytes('c'.code, 'a'.code, 'f'.code, 0xC3)))
        assertTrue(a.hasPending)
        assertEquals("é!", a.push(bytes(0xA9, '!'.code)))
        assertFalse(a.hasPending)
    }

    @Test fun emojiSplitOneBytePerPiece() {
        val a = Utf8Assembler()
        val smile = "🙂".toByteArray(Charsets.UTF_8) // F0 9F 99 82
        assertEquals(4, smile.size)
        val out = smile.map { a.push(byteArrayOf(it)) }
        assertEquals(listOf("", "", "", "🙂"), out)
    }

    @Test fun everySplitOfMixedTextReassembles() {
        val text = "Knight → f7, check ♔! 🙂 naïve “quotes” 中文"
        val all = text.toByteArray(Charsets.UTF_8)
        for (cut1 in 0..all.size) for (cut2 in cut1..all.size) {
            val a = Utf8Assembler()
            val got = a.push(all.copyOfRange(0, cut1)) + a.push(all.copyOfRange(cut1, cut2)) +
                a.push(all.copyOfRange(cut2, all.size)) + a.flush()
            assertEquals("cuts $cut1/$cut2", text, got)
        }
    }

    @Test fun emittedPiecesNeverContainReplacementForValidInput() {
        val all = "é🙂中".toByteArray(Charsets.UTF_8)
        val a = Utf8Assembler()
        val pieces = all.map { a.push(byteArrayOf(it)) }
        assertTrue(pieces.none { '�' in it })
        assertEquals("é🙂中", pieces.joinToString(""))
    }

    @Test fun malformedBytesBecomeReplacementCharacters() {
        val a = Utf8Assembler()
        // A stray continuation byte is not held back.
        assertEquals("a�", a.push(bytes('a'.code, 0x80)))
        // An invalid lead byte (0xFF) is not held back either.
        assertEquals("�b", a.push(bytes(0xFF, 'b'.code)))
        assertFalse(a.hasPending)
    }

    @Test fun truncatedSequenceAtEndIsFlushedAsReplacement() {
        val a = Utf8Assembler()
        assertEquals("x", a.push(bytes('x'.code, 0xE4, 0xB8)))
        assertTrue(a.hasPending)
        assertEquals("�", a.flush())
        assertFalse(a.hasPending)
    }

    @Test fun completeLengthBoundaries() {
        assertEquals(0, Utf8Assembler.completeLength(bytes(0xF0, 0x9F, 0x99)))
        assertEquals(4, Utf8Assembler.completeLength(bytes(0xF0, 0x9F, 0x99, 0x82)))
        assertEquals(1, Utf8Assembler.completeLength(bytes('a'.code, 0xC3)))
        assertEquals(0, Utf8Assembler.completeLength(ByteArray(0)))
    }
}
