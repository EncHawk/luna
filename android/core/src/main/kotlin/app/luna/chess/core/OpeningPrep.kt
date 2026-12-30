package app.luna.chess.core

import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Score
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveTree
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * The opening studio (port of server/prep and the desktop Openings page): studies of editable chapters, the bundled
 * CC0 opening book, and a memory of where the player's openings go wrong. Paths are UCI moves from the chapter's start.
 */
interface OpeningPrep {
    /** Studies with their chapters, in the desktop's order. */
    val studies: StateFlow<List<PrepStudy>>

    /** Positions where preparation went wrong, worst first. */
    val weakSpots: StateFlow<List<PrepMemory>>

    /** The pickable mainstream openings for each side. */
    suspend fun starters(): List<OpeningStarter>
    /** Opens a starter's chapter, creating it the first time; edits to an existing chapter are kept. */
    suspend fun openStarter(label: String): OpenedChapter

    /** Named book lines by name or ECO; an empty query gives an empty list. */
    suspend fun search(query: String, limit: Int = 50): List<OpeningLine>
    /** Makes a chapter from a book line, in [studyId] or (null) in a study for [side]. */
    suspend fun addOpening(openingId: String, side: Side?, studyId: String? = null): OpenedChapter
    suspend fun theory(fen: String): TheoryView

    suspend fun createStudy(title: String): String
    suspend fun renameStudy(studyId: String, title: String)
    suspend fun deleteStudy(studyId: String)
    suspend fun createChapter(studyId: String, title: String, side: Side?, initialFen: String = MoveTree.START_FEN): String
    /** Every game in the PGN becomes a chapter; returns their ids. */
    suspend fun importPgn(studyId: String, pgn: String, side: Side?): List<String>
    suspend fun exportPgn(chapterId: String): String

    suspend fun chapter(chapterId: String): PrepChapter?
    /** Saves an edited chapter and returns it with its new revision. Throws [PrepConflictException] when it changed elsewhere. */
    suspend fun save(chapter: PrepChapter): PrepChapter
    suspend fun deleteChapter(chapterId: String)

    /** Judges a move the user played from [path] with Stockfish and remembers it. The chapter itself is not changed. */
    suspend fun record(chapterId: String, path: List<String>, uci: String): PrepObservation
    /** Compares the opening moves of the stored games with the repertoire and remembers the differences. */
    suspend fun scanGames(): PrepScan

    /** Lines the book or saved exploration adds at [path], beside the chapter's own. */
    suspend fun variations(chapterId: String, path: List<String>): List<VariationGroup>
    /** Other openings and chapters that reach a position on this line by a different move order. */
    suspend fun sharedPositions(chapterId: String, path: List<String>): List<SharedPosition>

    /** Searches past the end of theory from [path]. Finished positions are stored; cancelling the flow keeps them. */
    fun explore(chapterId: String, path: List<String>, options: PrepExploreOptions = PrepExploreOptions()): Flow<PrepExploreEvent>
}

class PrepConflictException : IllegalStateException("This chapter changed since it was opened. Open it again to go on.")

data class PrepStudy(val id: String, val title: String, val chapters: List<PrepChapterInfo>)
data class PrepChapterInfo(val id: String, val title: String, val side: Side?, val moves: Int)
data class PrepChapter(val id: String, val studyId: String, val title: String, val revision: Int, /** Whose repertoire this is. */ val side: Side?, val tree: MoveTree)
data class OpenedChapter(val chapterId: String, val path: List<String>)

data class OpeningStarter(val label: String, val side: Side, val uci: List<String>, val sans: List<String>, val fen: String)
data class OpeningLine(val id: String, val eco: String, val name: String, val uci: List<String>, val sans: List<String>)
data class TheoryMove(val uci: String, val san: String, val names: List<String>)
data class TheoryView(val known: Boolean, val names: List<String>, val moves: List<TheoryMove>)

enum class PrepFlag(val label: String) {
    LEFT_THEORY("Left theory"), REPERTOIRE_DEVIATION("Off your repertoire"), ENGINE_MISTAKE("Mistake"), UNPREPARED_SURPRISE("Not prepared for this"),
}
enum class PrepTrend { IMPROVING, WORSENING, STEADY, UNKNOWN }

data class PrepObservation(
    val fen: String, val uci: String, val san: String,
    /** Null while Stockfish has not judged the move; never guessed. */
    val classification: Classification?, val loss: Double?, val score: Score?,
    val flags: Set<PrepFlag>, val bookMoves: List<String>, val preparedMoves: List<String>, val bestSan: String?,
)
data class PrepMemory(
    val fen: String, val seen: Int, val errors: Int, val lastSeenMillis: Long, val trend: PrepTrend, val flags: Set<PrepFlag>,
    val last: PrepObservation, /** Where to study it, when a chapter holds the position. */ val at: OpenedChapter?,
)
data class PrepScan(val games: Int, val remembered: Int, val skippedUnknownSide: Int)

enum class PrepSource { STUDY, BOOK, ENGINE }
data class PrepVariation(val source: PrepSource, val uci: List<String>, val sans: List<String>, val name: String?, val summary: String, val score: Score?)
data class VariationGroup(val path: List<String>, val after: String, val variations: List<PrepVariation>)
/** [open] is set when a saved chapter has the position; otherwise [name] is a book opening. */
data class SharedPosition(val fen: String, val name: String, val sans: List<String>, val open: OpenedChapter?, val newMoves: List<TheoryMove>)

data class PrepExploreOptions(val depth: Int = 16, val multiPv: Int = 3, val maxPositions: Int = 8)
sealed interface PrepExploreEvent {
    data class Progress(val done: Int, val total: Int, val depth: Int) : PrepExploreEvent
    /** A finished position was added to the chapter, which now has this content. */
    data class Found(val path: List<String>, val insights: List<String>, val chapter: PrepChapter) : PrepExploreEvent
}
