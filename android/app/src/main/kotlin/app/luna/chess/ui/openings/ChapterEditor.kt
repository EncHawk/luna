package app.luna.chess.ui.openings

import app.luna.chess.core.OpeningPrep
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepConflictException
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.tree.MoveTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The UCI moves from the chapter's start to [id]. Node ids change when a chapter is loaded again; paths do not. */
fun MoveTree.uciPath(id: Int): List<String> = path(id).map { node(it).uci }

fun MoveTree.find(path: List<String>): Int? = path.fold(MoveTree.ROOT as Int?) { at, uci -> at?.let { child(it, uci) } }

/** The last position on [path] that still exists. */
fun MoveTree.nearest(path: List<String>): Int = path.fold(MoveTree.ROOT) { at, uci -> child(at, uci) ?: return at }

typealias ChapterChange = (PrepChapter) -> PrepChapter

/** A change to the move at [path]; nothing happens when that move is gone. */
fun treeChange(path: List<String>, change: MoveTree.(Int) -> MoveTree): ChapterChange =
    { c -> c.tree.find(path)?.let { c.copy(tree = c.tree.change(it)) } ?: c }

/** Adds the moves of [line] (positions after each move) from the chapter's start; known moves are followed. */
fun lineChange(line: List<PositionView>): ChapterChange = { c ->
    c.copy(tree = line.fold(c.tree to MoveTree.ROOT) { (tree, at), v -> tree.add(at, v.lastMove!!.uci, v.lastMove!!.san, v.fen) }.first)
}

data class SaveProblem(val message: String, /** The stored chapter keeps changing under the player: only opening it again helps. */ val conflict: Boolean = false)

/**
 * One open chapter. A change shows at once and is saved behind it, one save at a time. Changes are kept as functions
 * until they are stored, so when the chapter changed elsewhere meanwhile (an exploration adds moves) they are applied
 * again to the newer version instead of overwriting it. Main thread only.
 */
class ChapterEditor(
    private val prep: OpeningPrep,
    private val scope: CoroutineScope,
    opened: PrepChapter,
    private val onShown: (ChapterEditor) -> Unit,
    private val onProblem: (ChapterEditor, SaveProblem?) -> Unit,
) {
    var shown: PrepChapter = opened
        private set
    private var stored = opened
    private val unsaved = ArrayDeque<ChapterChange>()
    private var saving: Job? = null

    fun edit(change: ChapterChange) {
        unsaved += change
        shown = change(shown)
        onShown(this)
        save()
    }

    /** Takes over a newer stored version, with the unsaved changes on top. */
    fun adopt(latest: PrepChapter) {
        if (latest.id != stored.id || latest.revision <= stored.revision) return
        stored = latest
        shown = unsaved.fold(latest) { c, change -> change(c) }
        onShown(this)
    }

    fun save() {
        if (saving?.isActive == true) return
        // Leaving the screen must not lose a move that was already on the board.
        saving = scope.launch { withContext(NonCancellable) { drain() } }
    }

    /** Waits for the running save; true when everything is stored. */
    suspend fun settled(): Boolean { saving?.join(); return unsaved.isEmpty() }

    private suspend fun drain() {
        var conflicts = 0
        while (unsaved.isNotEmpty()) {
            val count = unsaved.size
            val next = unsaved.fold(stored) { c, change -> change(c) }
            try {
                val revision = if (next == stored) stored.revision else prep.save(next).revision
                repeat(count) { unsaved.removeFirst() }
                if (revision > stored.revision) stored = next.copy(revision = revision)
                conflicts = 0
                onProblem(this, null)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val latest = if (t is PrepConflictException && conflicts++ < 3) runCatching { prep.chapter(stored.id) }.getOrNull() else null
                if (latest == null) { onProblem(this, SaveProblem(t.message ?: "The chapter could not be saved.", t is PrepConflictException)); return }
                adopt(latest)
            }
        }
    }
}
