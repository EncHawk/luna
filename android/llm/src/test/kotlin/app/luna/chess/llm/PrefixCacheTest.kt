package app.luna.chess.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrefixCacheTest {
    @Test fun lruEvictsAndReleases() {
        val released = ArrayList<Long>()
        val c = PrefixCache<Long>(3) { released += it }
        c.put("beginner", 1); c.put("intermediate", 2); c.put("advanced", 3)
        assertEquals(1L, c.get("beginner")) // now most recent
        c.put("other", 4)
        assertEquals(listOf(2L), released)
        assertNull(c.get("intermediate"))
        assertEquals(listOf("advanced", "beginner", "other"), c.keys)
    }

    @Test fun replacingReleasesOldValue() {
        val released = ArrayList<Long>()
        val c = PrefixCache<Long>(3) { released += it }
        c.put("k", 1); c.put("k", 2)
        assertEquals(listOf(1L), released)
        assertEquals(2L, c.get("k"))
    }

    @Test fun clearAndRemoveRelease() {
        val released = ArrayList<Long>()
        val c = PrefixCache<Long>(3) { released += it }
        c.put("a", 1); c.put("b", 2); c.put("c", 3)
        c.remove("b")
        c.clear()
        assertEquals(setOf(1L, 2L, 3L), released.toSet())
        assertEquals(0, c.size)
    }

    @Test fun keyIsSha256OfPrefixText() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", PrefixCache.keyOf(""))
        assertNotEquals(PrefixCache.keyOf("level a"), PrefixCache.keyOf("level b"))
    }
}
