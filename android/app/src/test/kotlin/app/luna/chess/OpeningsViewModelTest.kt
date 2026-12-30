package app.luna.chess

import androidx.lifecycle.SavedStateHandle
import app.luna.chess.coach.openings.Openings
import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepConflictException
import app.luna.chess.core.PrepExploreEvent
import app.luna.chess.core.PrepExploreOptions
import app.luna.chess.core.PrepFlag
import app.luna.chess.core.PrepObservation
import app.luna.chess.core.TheoryView
import app.luna.chess.core.fake.FakeOpeningPrep
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Nag
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.di.AppContainer
import app.luna.chess.ui.openings.ChapterSections
import app.luna.chess.ui.openings.ChapterSheet
import app.luna.chess.ui.openings.ChapterUi
import app.luna.chess.ui.openings.HomeSheet
import app.luna.chess.ui.openings.HomeTab
import app.luna.chess.ui.openings.OpeningsViewModel
import app.luna.chess.ui.openings.Tone
import app.luna.chess.ui.openings.Verdict
import app.luna.chess.ui.openings.describe
import app.luna.chess.ui.openings.find
import app.luna.chess.ui.openings.numbered
import app.luna.chess.ui.openings.uciPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OpeningsViewModelTest : VmTest() {
    private val fresh = FakeOpeningPrep(sample = false)
    private val handle = SavedStateHandle()

    private fun vm(prep: OpeningPrep = fresh, saved: SavedStateHandle = handle): OpeningsViewModel {
        val base = container
        return OpeningsViewModel(object : AppContainer by base { override val openings = prep }, saved)
    }
    private val OpeningsViewModel.ch: ChapterUi get() = state.value.chapter!!
    private val OpeningsViewModel.sans get() = ch.tree.path(ch.current).map { ch.tree.node(it).san }
    private suspend fun stored(id: String): PrepChapter = fresh.chapter(id)!!
    private fun MoveTree.has(vararg uci: String) = find(uci.toList()) != null
    private val italian = listOf("e2e4", "e7e5", "g1f3", "b8c6", "f1c4", "f8c5")

    // ---- Home ----------------------------------------------------------------------------

    @Test fun oneTapOpensAPlayableOpening() = test {
        val vm = vm(); advanceUntilIdle()
        assertTrue(vm.state.value.starters!!.any { it.side == Side.WHITE } && vm.state.value.starters!!.any { it.side == Side.BLACK })
        assertNull(vm.state.value.chapter)
        vm.openStarter("Caro-Kann"); vm.openStarter("Caro-Kann"); advanceUntilIdle()
        assertEquals("Caro-Kann", vm.ch.chapter.title)
        assertEquals(listOf("e4", "c6", "d4", "d5", "Nc3", "dxe4"), vm.sans)
        assertEquals("the board shows the player's side", Side.BLACK, vm.ch.orientation)
        assertTrue(vm.ch.view.legalMoves.isNotEmpty()); assertTrue(vm.ch.book!!.known)
        assertNull(vm.state.value.busy)
        assertEquals(1, fresh.studies.value.sumOf { it.chapters.size })
    }

    @Test fun theLastOpeningTappedWins() = test {
        val vm = vm(); advanceUntilIdle()
        vm.openStarter("Italian"); vm.openStarter("French"); advanceUntilIdle()
        assertEquals("French", vm.ch.chapter.title)
    }

    @Test fun searchWaitsForThePlayerAndAddsForTheChosenSide() = test {
        val vm = vm(); advanceUntilIdle()
        vm.setQuery("naj"); assertNull(vm.state.value.results)
        vm.setQuery("english attack"); advanceUntilIdle()
        val hit = vm.state.value.results!!.single()
        assertEquals("Sicilian Defense: Najdorf Variation, English Attack", hit.name)
        vm.setSide(Side.BLACK); vm.addOpening(hit.id, hit.name); vm.addOpening(hit.id, hit.name); advanceUntilIdle()
        assertEquals(Side.BLACK, vm.ch.chapter.side); assertEquals(hit.uci, vm.ch.path)
        assertEquals("a double tap adds one chapter", 1, fresh.studies.value.sumOf { it.chapters.size })
        vm.closeChapter(); vm.setQuery("zzz"); advanceUntilIdle(); assertEquals(0, vm.state.value.results!!.size)
        vm.setQuery(""); assertEquals(0, vm.state.value.results!!.size)
    }

    @Test fun failuresOnTheHomePageCanBeRetried() = test {
        var broken = true
        val prep = object : OpeningPrep by fresh {
            override suspend fun starters() = if (broken) throw IllegalStateException("No book") else fresh.starters()
            override suspend fun openStarter(label: String) = if (broken) throw IllegalStateException("Disk full") else fresh.openStarter(label)
        }
        val vm = vm(prep); advanceUntilIdle()
        assertEquals("No book", vm.state.value.startersError)
        vm.openStarter("Italian"); advanceUntilIdle()
        assertEquals("Disk full", vm.state.value.error); assertNull(vm.state.value.chapter); assertNull(vm.state.value.busy)
        broken = false
        vm.loadStarters(); vm.openStarter("Italian"); advanceUntilIdle()
        assertNull(vm.state.value.startersError); assertNull(vm.state.value.error); assertNotNull(vm.state.value.chapter)
    }

    @Test fun studiesChaptersAndImports() = test {
        val vm = vm(); advanceUntilIdle()
        vm.openSheet(HomeSheet.NewChapter(null)); vm.createChapter(null, " My line ", Side.BLACK); vm.createChapter(null, "Twice", null); advanceUntilIdle()
        assertEquals("My line", vm.ch.chapter.title); assertTrue(vm.ch.atRoot); assertNull(vm.state.value.sheet)
        assertEquals(listOf("My openings"), fresh.studies.value.map { it.title }); assertEquals(1, fresh.studies.value.single().chapters.size)
        vm.closeChapter()

        vm.openSheet(HomeSheet.Import(null)); vm.importPgn(null, "1. e4 Ke3", Side.WHITE); advanceUntilIdle()
        assertNotNull("the form stays open and says why", vm.state.value.sheetError); assertNotNull(vm.state.value.sheet)
        assertEquals("no empty study is left behind", 1, fresh.studies.value.size)
        vm.importPgn(null, "[Event \"A\"]\n\n1. e4 *\n\n[Event \"B\"]\n\n1. d4 *", Side.WHITE); advanceUntilIdle()
        assertEquals(HomeTab.CHAPTERS, vm.state.value.tab); assertEquals("2 chapters added.", vm.state.value.message); assertNull(vm.state.value.sheet)

        val study = fresh.studies.value.last()
        vm.renameStudy(study.id, "Club games"); advanceUntilIdle(); assertEquals("Club games", vm.state.value.studies.last().title)
        vm.deleteStudy(study.id); advanceUntilIdle(); assertEquals(1, vm.state.value.studies.size)
    }

    @Test fun weakSpotsOpenWhereTheyHappened() = test {
        val sample = FakeOpeningPrep()
        val vm = vm(sample); advanceUntilIdle()
        assertEquals(3, vm.state.value.weakSpots.size)
        val spot = vm.state.value.weakSpots.first()
        vm.openSpot(spot); advanceUntilIdle()
        assertEquals(spot.at!!.path, vm.ch.path); assertEquals(spot.fen, vm.ch.node.fen)
        vm.scanGames(); advanceUntilIdle()
        assertTrue(vm.state.value.scanNote!!.startsWith("Checked 3 games")); assertFalse(vm.state.value.scanning)
    }

    // ---- Playing and saving ----------------------------------------------------------------

    @Test fun aMoveIsSavedThenJudged() = test {
        val order = ArrayList<String>()
        val prep = object : OpeningPrep by fresh {
            override suspend fun save(chapter: PrepChapter) = fresh.save(chapter).also { order += "save" }
            override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation {
                assertTrue("saved before it is judged", stored(chapterId).tree.has(*(path + uci).toTypedArray()))
                order += "record $uci"; return fresh.record(chapterId, path, uci)
            }
        }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        vm.play("c2c3"); assertEquals("c3", vm.sans.last()); assertEquals(Verdict.Checking, vm.ch.verdict)
        advanceUntilIdle()
        assertEquals("a known move is only judged", listOf("record c2c3"), order)
        assertEquals("Book move", describe(vm.ch.verdict!!, "c3").label)
        vm.play("a7a6"); advanceUntilIdle()
        assertEquals(listOf("record c2c3", "save", "record a7a6"), order)
        vm.play("a7a5"); assertEquals("an illegal move changes nothing", "a6", vm.sans.last())
        vm.goToPath(italian.dropLast(2)); assertNull("no verdict from another position", vm.ch.verdict)
        vm.play("f1b5"); advanceUntilIdle()
        val text = describe(vm.ch.verdict!!, "Bb5")
        assertEquals("Off your repertoire", text.label); assertTrue(text.detail, "You prepared Bc4" in text.detail)
        assertEquals("the main line stays", "Bc4", vm.ch.tree.node(vm.ch.tree.siblings(vm.ch.current).first()).san)
    }

    @Test fun rapidMovesAreSavedInOrderAndNoneIsLost() = test {
        var saves = 0; var running = 0
        val prep = object : OpeningPrep by fresh {
            override suspend fun save(chapter: PrepChapter): PrepChapter {
                saves++; running++; assertEquals("one save at a time", 1, running)
                kotlinx.coroutines.delay(50)
                return fresh.save(chapter).also { running-- }
            }
        }
        val vm = vm(prep); vm.openStarter("London"); advanceUntilIdle()
        val moves = listOf("e2e3", "b8c6", "c2c3", "d8b6", "d1b3", "c5c4", "b3c2")
        moves.forEach(vm::play)
        assertEquals("Qc2", vm.sans.last())
        vm.closeChapter() // leaving at once must not lose them
        advanceUntilIdle()
        val chapter = fresh.studies.value.single().chapters.single()
        val tree = stored(chapter.id).tree
        assertNotNull(tree.find(listOf("d2d4", "d7d5", "g1f3", "g8f6", "c1f4", "c7c5") + moves))
        assertTrue("$saves saves for ${moves.size} moves", saves < moves.size)
        assertNull(vm.state.value.error)
    }

    @Test fun aConflictKeepsBothSides() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        val id = vm.ch.chapter.id
        fresh.save(stored(id).copy(title = "Renamed elsewhere"))
        vm.play("h2h3"); advanceUntilIdle()
        assertNull(vm.ch.problem)
        assertEquals("Renamed elsewhere", vm.ch.chapter.title); assertEquals("h3", vm.sans.last())
        assertEquals("Renamed elsewhere", stored(id).title); assertNotNull(stored(id).tree.find(italian + "h2h3"))
        assertTrue(vm.ch.verdict is Verdict.Judged)
    }

    @Test fun aConflictThatWillNotEndOffersToOpenAgain() = test {
        var stuck = true
        val prep = object : OpeningPrep by fresh { override suspend fun save(chapter: PrepChapter) = if (stuck) throw PrepConflictException() else fresh.save(chapter) }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        vm.play("h2h3"); advanceUntilIdle()
        assertTrue(vm.ch.problem!!.conflict); assertNull("an unsaved move is not judged", vm.ch.verdict)
        stuck = false
        vm.reopen(); advanceUntilIdle()
        assertNull(vm.ch.problem); assertEquals("Bc5", vm.sans.last())
    }

    @Test fun aFailedSaveIsShownAndTriedAgain() = test {
        var full = true
        val prep = object : OpeningPrep by fresh { override suspend fun save(chapter: PrepChapter) = if (full) throw IllegalStateException("Disk full") else fresh.save(chapter) }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        val id = vm.ch.chapter.id
        vm.play("h2h3"); advanceUntilIdle()
        assertEquals("Disk full", vm.ch.problem!!.message); assertFalse(vm.ch.problem!!.conflict)
        assertEquals("the move stays on the board", "h3", vm.sans.last())
        full = false; vm.saveAgain(); advanceUntilIdle()
        assertNull(vm.ch.problem); assertNotNull(stored(id).tree.find(italian + "h2h3"))
        full = true; vm.play("a7a6"); vm.closeChapter(); advanceUntilIdle()
        assertTrue(vm.state.value.error!!, "could not be saved" in vm.state.value.error!!)
    }

    @Test fun aLateVerdictStaysWithItsMove() = test {
        val gate = CompletableDeferred<Unit>()
        val prep = object : OpeningPrep by fresh {
            override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation { gate.await(); return fresh.record(chapterId, path, uci) }
        }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        vm.play("c2c3"); vm.step(-1); vm.play("e1g1"); advanceUntilIdle()
        assertEquals(Verdict.Checking, vm.ch.verdict)
        gate.complete(Unit); advanceUntilIdle()
        assertEquals("O-O", (vm.ch.verdict as Verdict.Judged).seen.san)
        vm.goToPath(italian + "c2c3"); assertEquals("c3", (vm.ch.verdict as Verdict.Judged).seen.san)
        // A verdict for a chapter that is no longer open is dropped.
        vm.play("g8f6"); vm.closeChapter(); vm.openStarter("French"); advanceUntilIdle()
        assertTrue(vm.ch.verdicts.isEmpty())
    }

    @Test fun anUnjudgedMoveSaysSoAndCanBeJudgedLater() = test {
        var offline = true
        val prep = object : OpeningPrep by fresh {
            override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation =
                if (offline) throw IllegalStateException("Stockfish is offline") else fresh.record(chapterId, path, uci)
        }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        vm.play("h2h3"); advanceUntilIdle()
        assertEquals("Not judged yet", describe(vm.ch.verdict!!, "h3").label)
        offline = false; vm.judgeAgain(); advanceUntilIdle()
        assertTrue(vm.ch.verdict is Verdict.Judged)
    }

    // ---- Arrows and Stockfish's line -----------------------------------------------------------

    @Test fun forwardFollowsTheChapterThenStockfishUnsaved() = test {
        var records = 0
        val prep = object : OpeningPrep by fresh {
            override suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation { records++; return fresh.record(chapterId, path, uci) }
        }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        val before = stored(vm.ch.chapter.id)
        vm.toStart(); assertTrue(vm.ch.atRoot)
        repeat(6) { vm.step(1) }; assertEquals(italian, vm.ch.path)
        vm.toEnd(); val end = vm.ch.path
        vm.step(1); assertTrue("waits for a real answer", vm.ch.wantsBest)
        advanceUntilIdle()
        assertTrue(vm.walk.state.value.away); assertFalse(vm.ch.wantsBest)
        vm.step(1); advanceUntilIdle()
        val walked = vm.walk.state.value
        assertEquals(2, walked.tree!!.path(walked.current).size)
        vm.play(walked.view!!.legalMoves.first().uci); advanceUntilIdle()
        assertEquals("nothing is saved or recorded on Stockfish's line", before, stored(vm.ch.chapter.id)); assertEquals(0, records)
        assertEquals(end, vm.ch.path)
        vm.step(-1); vm.step(-1); advanceUntilIdle()
        assertFalse(vm.walk.state.value.away); assertEquals("the engine is back on the chapter's position", 18, vm.live.state.value.depth)
        vm.step(-1); assertEquals(end.dropLast(1), vm.ch.path)
        vm.toEnd(); vm.step(1); vm.step(-1); advanceUntilIdle()
        assertFalse("back cancels a waiting move", vm.walk.state.value.away)
    }

    @Test fun stockfishsLineCanBeKept() = test {
        val vm = vm(); vm.openStarter("Italian"); vm.toEnd(); advanceUntilIdle()
        vm.toEnd(); val end = vm.ch.path
        repeat(3) { vm.step(1); advanceUntilIdle() }
        val line = vm.walk.state.value.let { it.tree!!.uciPath(it.current) }
        vm.keepWalk(); advanceUntilIdle()
        assertFalse(vm.walk.state.value.away); assertEquals(end + line, vm.ch.path)
        assertNotNull(stored(vm.ch.chapter.id).tree.find(end + line))
    }

    @Test fun withTheEngineOffForwardStopsAtTheEnd() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        vm.toEnd(); vm.live.toggle()
        assertFalse(vm.ch.canNext(vm.live.state.value, vm.walk.state.value))
        vm.step(1); advanceUntilIdle(); assertFalse(vm.walk.state.value.away)
        vm.live.toggle(); advanceUntilIdle(); assertEquals(18, vm.live.state.value.depth)
    }

    // ---- Editing -------------------------------------------------------------------------------

    @Test fun notesPromotionAndDeletingAreSaved() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        val id = vm.ch.chapter.id
        vm.goToPath(italian.dropLast(2)); vm.play("f1b5"); vm.setComment("The Spanish"); vm.toggleNag(Nag.INTERESTING); vm.promote(); advanceUntilIdle()
        val node = stored(id).tree.let { it.node(it.find(italian.dropLast(2) + "f1b5")!!) }
        assertEquals("The Spanish", node.comment); assertEquals(setOf(Nag.INTERESTING), node.nags)
        assertTrue(stored(id).tree.isMainline(node.id))
        vm.toggleNag(Nag.INTERESTING); advanceUntilIdle(); assertTrue(vm.ch.node.nags.isEmpty())
        vm.openChapterSheet(ChapterSheet.DELETE_MOVES); vm.deleteFromHere(); advanceUntilIdle()
        assertEquals("the board goes to the move before", italian.dropLast(2), vm.ch.path); assertNull(vm.ch.sheet)
        assertNull(stored(id).tree.find(italian.dropLast(2) + "f1b5"))
        assertEquals(vm.ch.view.fen, container.chess.view(vm.ch.node.fen).fen)
    }

    @Test fun renameSideShareAndDelete() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        val id = vm.ch.chapter.id
        vm.rename("  Quiet Italian "); vm.flip(); vm.setChapterSide(Side.BLACK); advanceUntilIdle()
        assertEquals("Quiet Italian", stored(id).title); assertEquals(Side.BLACK, stored(id).side); assertEquals(Side.BLACK, vm.ch.orientation)
        vm.flip(); assertEquals(Side.WHITE, vm.ch.orientation)
        vm.sharePgn(); advanceUntilIdle()
        assertEquals(ChapterSheet.PGN, vm.ch.sheet); assertTrue("Quiet Italian" in vm.ch.pgn && "Bc4" in vm.ch.pgn)
        vm.deleteChapter(); advanceUntilIdle()
        assertNull(vm.state.value.chapter); assertNull(fresh.chapter(id)); assertNull(vm.state.value.error)
    }

    // ---- Explore ---------------------------------------------------------------------------------

    @Test fun exploringAddsToTheChapterWhileThePlayerGoesOn() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        val id = vm.ch.chapter.id
        vm.setPositions(4); vm.explore(); vm.explore()
        while (vm.ch.explore.found.isEmpty()) { testScheduler.advanceTimeBy(5); testScheduler.runCurrent() }
        vm.play("h2h3"); vm.setComment("Mine") // saved against a chapter the search keeps changing
        advanceUntilIdle()
        assertFalse(vm.ch.explore.running); assertEquals("one search, not two", 4, vm.ch.explore.found.size)
        assertEquals("h3", vm.sans.last()); assertNull(vm.ch.problem)
        val tree = stored(id).tree
        assertEquals("Mine", tree.node(tree.find(italian + "h2h3")!!).comment)
        vm.ch.explore.found.forEach { assertNotNull(tree.find(it.path)); assertNotNull(vm.ch.tree.find(it.path)) }
        vm.goToPath(vm.ch.explore.found.last().path); assertEquals(vm.ch.explore.found.last().path, vm.ch.path)
    }

    @Test fun exploringStopsWhenAskedAndWhenLeaving() = test {
        var ended = 0
        val prep = object : OpeningPrep by fresh {
            override fun explore(chapterId: String, path: List<String>, options: PrepExploreOptions): Flow<PrepExploreEvent> = fresh.explore(chapterId, path, options).onCompletion { ended++ }
        }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        val id = vm.ch.chapter.id
        vm.setPositions(16); vm.explore()
        while (vm.ch.explore.found.size < 2) { testScheduler.advanceTimeBy(5); testScheduler.runCurrent() }
        vm.stopExploring(); advanceUntilIdle()
        assertEquals(1, ended); assertFalse(vm.ch.explore.running); assertEquals(2, vm.ch.explore.found.size)
        assertEquals("what was found is kept", stored(id).tree, vm.ch.tree)
        vm.explore(); testScheduler.advanceTimeBy(5); testScheduler.runCurrent(); vm.closeChapter(); advanceUntilIdle()
        assertEquals(2, ended); assertNull(vm.state.value.chapter)
    }

    @Test fun lookupsFollowTheBoardOnlyWhileTheyAreOpen() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        assertTrue(vm.ch.lookups.variations.isEmpty())
        vm.goToPath(italian.dropLast(2)); vm.toggleSection(ChapterSections.EXPLORE); advanceUntilIdle()
        val group = vm.ch.lookups.variations.single()
        val spanish = group.variations.first { it.sans.first() == "Bb5" }
        vm.addVariation(group.path, spanish); advanceUntilIdle()
        assertEquals("Bb5", vm.sans.last()); assertNotNull(stored(vm.ch.chapter.id).tree.find(group.path + spanish.uci))
        vm.step(-1); advanceUntilIdle()
        assertFalse("an added line is not offered again", vm.ch.lookups.variations.single().variations.any { it.source != app.luna.chess.core.PrepSource.STUDY && it.sans.first() == "Bb5" })
    }

    // ---- State ---------------------------------------------------------------------------------

    @Test fun theBoardSurvivesProcessDeath() = test {
        val vm = vm(); vm.openStarter("French"); advanceUntilIdle()
        vm.step(-1); vm.flip(); vm.toggleSection(ChapterSections.MOVES); advanceUntilIdle()
        val saved = SavedStateHandle(handle.keys().associateWith { handle.get<Any?>(it) })
        val again = vm(saved = saved); advanceUntilIdle()
        assertEquals(vm.ch.path, again.ch.path); assertEquals(vm.ch.chapter.id, again.ch.chapter.id)
        assertEquals(Side.WHITE, again.ch.orientation); assertEquals(ChapterSections.MOVES, again.ch.section)
        again.toStart(); assertTrue(vm(saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })).also { advanceUntilIdle() }.ch.atRoot)
        again.closeChapter(); advanceUntilIdle()
        val home = vm(saved = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })); advanceUntilIdle()
        assertNull("Back to the home page is remembered too", home.state.value.chapter)
    }

    @Test fun aLinkOpensItsChapterAndAMissingOneSaysSo() = test {
        val id = fresh.openStarter("Italian").chapterId
        val vm = vm(saved = SavedStateHandle(mapOf("chapterId" to id))); advanceUntilIdle()
        assertEquals("opens where the lines part", listOf("e4", "e5", "Nf3", "Nc6", "Bc4", "Bc5"), vm.sans)
        val gone = vm(saved = SavedStateHandle(mapOf("chapterId" to "nope"))); advanceUntilIdle()
        assertNull(gone.state.value.chapter); assertEquals("That chapter no longer exists.", gone.state.value.error)
    }

    @Test fun aSlowBookAnswerNeverLandsOnAnotherPosition() = test {
        val prep = object : OpeningPrep by fresh {
            override suspend fun theory(fen: String): TheoryView { kotlinx.coroutines.delay(if (" b " in fen) 500 else 5); return fresh.theory(fen) }
        }
        val vm = vm(prep); vm.openStarter("Italian"); advanceUntilIdle()
        vm.step(-1); assertNull(vm.ch.book); vm.step(-1); advanceUntilIdle()
        assertTrue(vm.ch.book!!.moves.any { it.san == "Bc4" })
    }

    @Test fun lunaIsAskedAboutTheMoveFromBeforeIt() = test {
        val vm = vm(); vm.openStarter("Italian"); advanceUntilIdle()
        vm.play("c2c3"); advanceUntilIdle()
        val topic = vm.topic()!!
        assertEquals("Explain c3", topic.label); assertTrue(topic.question, "marked a good move" in topic.question)
        assertEquals(vm.ch.tree.fenAt(vm.ch.tree.find(italian)!!), topic.at!!.fen)
        vm.explainFromBadge(); advanceUntilIdle()
        assertEquals(ChapterSheet.LUNA, vm.ch.sheet); assertEquals(topic.at!!.fen, container.lunaRequests.last().fen)
    }

    // ---- Words ---------------------------------------------------------------------------------

    private fun seen(flags: Set<PrepFlag>, verdict: Classification?, book: List<String> = emptyList(), prepared: List<String> = emptyList(), best: String? = null) =
        Verdict.Judged(PrepObservation(MoveTree.START_FEN, "g1f3", "Nf3", verdict, null, null, flags, book, prepared, best))

    @Test fun verdictsNeverClaimMoreThanIsKnown() {
        assertEquals("Not judged yet", describe(seen(setOf(PrepFlag.LEFT_THEORY), null), "Nf3").label)
        assertEquals(Tone.BAD to true, describe(seen(setOf(PrepFlag.ENGINE_MISTAKE), Classification.MISTAKE, best = "e4"), "Nf3").let { it.tone to ("Stockfish prefers e4" in it.detail) })
        assertEquals("a repertoire with only this move is not left", "Not judged yet", describe(seen(setOf(PrepFlag.REPERTOIRE_DEVIATION), null, prepared = listOf("Nf3")), "Nf3").label)
        assertEquals("Out of the book", describe(seen(setOf(PrepFlag.LEFT_THEORY), Classification.BEST), "Nf3").label)
        assertEquals("Not prepared for this", describe(seen(setOf(PrepFlag.UNPREPARED_SURPRISE), null), "Nf3").label)
        assertEquals("1.e4 e5 2.Nf3", numbered(listOf("e4", "e5", "Nf3")))
        assertEquals("3…Bc5 4.c3", numbered(listOf("Bc5", "c3"), "r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 3 3"))
    }

    /** The sample openings carry real names: each matches the bundled book at its last position. */
    @Test fun theFakeBookAgreesWithTheRealOne() = test {
        val table = Openings.readTable(Openings::class.java.getResource(Openings.BUNDLED_RESOURCE)!!.readText())
        val lines = ('a'..'e').flatMap { fresh.search(it.toString(), 500) }.distinctBy { it.id }
        assertTrue("${lines.size}", lines.size > 40)
        for (line in lines) {
            val fen = line.uci.fold(MoveTree.START_FEN) { f, u -> container.chess.play(f, u)!!.fen }
            val hit = table.entries.firstOrNull { it.key.split(' ').take(3) == fen.split(' ').take(3) }?.value
            assertEquals(line.sans.joinToString(" "), "${line.eco} ${line.name}", hit?.let { "${it.eco} ${it.name}" })
        }
    }
}
