package app.luna.chess.core

import app.luna.chess.core.fake.FakeOpeningPrep
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The fake studio keeps the promises the screen relies on. */
class FakeOpeningPrepTest {
    private suspend fun PrepChapter.plus(prep: FakeOpeningPrep, path: List<String>, uci: String): PrepChapter {
        val at = path.fold(MoveTree.ROOT) { n, u -> tree.child(n, u)!! }
        val fen = tree.fenAt(at)
        val san = prep.theory(fen).moves.firstOrNull { it.uci == uci }?.san ?: uci
        return copy(tree = tree.add(at, uci, san, app.luna.chess.core.fake.FakeChessGame().play(fen, uci)!!.fen).first)
    }

    @Test fun aStarterOpensOnceAndKeepsEdits() = runTest {
        val prep = FakeOpeningPrep(sample = false)
        assertTrue(prep.studies.value.isEmpty())
        val starters = prep.starters()
        assertEquals(setOf(Side.WHITE, Side.BLACK), starters.map { it.side }.toSet())
        val at = prep.openStarter("Italian")
        assertEquals(starters.first { it.label == "Italian" }.uci, at.path)
        val edited = prep.save(prep.chapter(at.chapterId)!!.plus(prep, at.path, "a2a3"))
        assertEquals(at, prep.openStarter("Italian"))
        assertEquals(edited, prep.chapter(at.chapterId))
        assertEquals(listOf("White openings"), prep.studies.value.map { it.title })
    }

    @Test fun anOldRevisionIsRefused() = runTest {
        val prep = FakeOpeningPrep(sample = false)
        val at = prep.openStarter("French")
        val chapter = prep.chapter(at.chapterId)!!
        prep.save(chapter.copy(title = "Mine"))
        try { prep.save(chapter.copy(title = "Old")); fail("saved over a newer chapter") } catch (_: PrepConflictException) {}
        assertEquals("Mine", prep.chapter(at.chapterId)!!.title)
    }

    @Test fun recordTellsBookFromDeviationAndRemembersIt() = runTest {
        val prep = FakeOpeningPrep(sample = false)
        val at = prep.openStarter("Italian")
        val before = at.path.dropLast(1) // Black to move after Bc4
        assertTrue(PrepFlag.LEFT_THEORY !in prep.record(at.chapterId, before, "f8c5").flags)
        assertTrue(prep.weakSpots.value.isEmpty())
        val own = at.path.dropLast(2) // White to move after Nc6, prepared Bc4
        prep.save(prep.chapter(at.chapterId)!!.plus(prep, own, "f1b5"))
        val seen = prep.record(at.chapterId, own, "f1b5")
        assertTrue(PrepFlag.REPERTOIRE_DEVIATION in seen.flags); assertEquals(listOf("Bc4"), seen.preparedMoves)
        assertEquals("Bb5", seen.san); assertTrue("Bb5" in seen.bookMoves)
        assertEquals(1, prep.weakSpots.value.single().errors)
    }

    @Test fun exploringStoresEveryPositionItReports() = runTest {
        val prep = FakeOpeningPrep(sample = false)
        val at = prep.openStarter("London")
        val events = prep.explore(at.chapterId, at.path, PrepExploreOptions(maxPositions = 3)).toList()
        val found = events.filterIsInstance<PrepExploreEvent.Found>()
        assertEquals(3, found.size)
        assertEquals(found.last().chapter, prep.chapter(at.chapterId))
        assertEquals(PrepExploreEvent.Progress(3, 3, 16), events.last())
    }

    @Test fun otherMoveOrdersReachTheSamePosition() = runTest {
        val prep = FakeOpeningPrep(sample = false)
        val at = prep.openStarter("London")
        val shared = prep.sharedPositions(at.chapterId, at.path)
        assertTrue(shared.any { it.name == "London System: Poisoned Pawn Variation" && it.sans.take(4) == listOf("d4", "Nf6", "Nf3", "d5") })
        val groups = prep.variations(at.chapterId, at.path.dropLast(2))
        assertTrue(groups.single().variations.any { it.source == PrepSource.STUDY })
    }

    @Test fun importsEveryGameAndTheSampleIsConsistent() = runTest {
        val prep = FakeOpeningPrep()
        val study = prep.createStudy("Mine")
        val ids = prep.importPgn(study, "[Event \"One\"]\n\n1. e4 e5 (1... c5) *\n\n[Event \"Two\"]\n\n1. d4 *", Side.WHITE)
        assertEquals(listOf("One", "Two"), prep.studies.value.last().chapters.map { it.title })
        assertTrue("(1... c5)" in prep.exportPgn(ids.first()))
        assertEquals(3, prep.weakSpots.value.size)
        for (spot in prep.weakSpots.value) {
            val chapter = prep.chapter(spot.at!!.chapterId)!!
            val node = spot.at!!.path.fold(MoveTree.ROOT) { n, u -> chapter.tree.child(n, u)!! }
            assertEquals(spot.fen, chapter.tree.fenAt(node))
        }
        prep.deleteStudy(study)
        assertNull(prep.chapter(ids.first())); assertFalse(prep.studies.value.any { it.id == study })
    }
}
