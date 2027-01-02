package app.luna.chess.ui.openings

import app.luna.chess.core.BoardPrefs
import app.luna.chess.core.OpeningLine
import app.luna.chess.core.OpeningStarter
import app.luna.chess.core.PrepChapter
import app.luna.chess.core.PrepFlag
import app.luna.chess.core.PrepMemory
import app.luna.chess.core.PrepObservation
import app.luna.chess.core.PrepStudy
import app.luna.chess.core.SharedPosition
import app.luna.chess.core.TheoryView
import app.luna.chess.core.VariationGroup
import app.luna.chess.core.model.Classification
import app.luna.chess.core.model.Opening
import app.luna.chess.core.model.PositionView
import app.luna.chess.core.model.Side
import app.luna.chess.core.tree.MoveNode
import app.luna.chess.core.tree.MoveTree
import app.luna.chess.ui.analyze.AnalysisUi
import app.luna.chess.ui.common.EngineWalkState

enum class HomeTab { OPENINGS, CHAPTERS, WEAK_SPOTS }

/** A form or question over the home page. */
sealed interface HomeSheet {
    data class NewChapter(val studyId: String?) : HomeSheet
    data class Import(val studyId: String?) : HomeSheet
    data object NewStudy : HomeSheet
    data class RenameStudy(val study: PrepStudy) : HomeSheet
    data class DeleteStudy(val study: PrepStudy) : HomeSheet
}

data class OpeningsState(
    val tab: HomeTab = HomeTab.OPENINGS,
    /** The colour picked on the home page: which openings are shown, and for whom a searched line is added. */
    val side: Side = Side.WHITE,
    /** Null while loading. */
    val starters: List<OpeningStarter>? = null,
    val startersError: String? = null,
    val query: String = "",
    /** Null while the search for [query] runs. */
    val results: List<OpeningLine>? = emptyList(),
    val studies: List<PrepStudy> = emptyList(),
    val weakSpots: List<PrepMemory> = emptyList(),
    /** What is being opened or made; one at a time. */
    val busy: String? = null,
    val scanning: Boolean = false,
    val scanNote: String? = null,
    val error: String? = null,
    val message: String? = null,
    val sheet: HomeSheet? = null,
    val sheetError: String? = null,
    val board: BoardPrefs = BoardPrefs(),
    val chapter: ChapterUi? = null,
)

object ChapterSections {
    const val BOOK = "book"
    const val ENGINE = "engine"
    const val MOVES = "moves"
    const val EXPLORE = "explore"
    const val WEAK_SPOTS = "weak"
}

enum class ChapterSheet { LUNA, RENAME, SIDE, SWITCH, PGN, DELETE_MOVES, DELETE_CHAPTER }

/** What is known about a move the player made. */
sealed interface Verdict {
    data object Checking : Verdict
    data class Judged(val seen: PrepObservation) : Verdict
    data class Failed(val message: String) : Verdict
}

data class LookupsUi(val loading: Boolean = false, val variations: List<VariationGroup> = emptyList(), val shared: List<SharedPosition> = emptyList(), val error: String? = null)

data class FoundLine(val path: List<String>, val sans: List<String>, val insights: List<String>)
data class ExploreUi(val running: Boolean = false, val done: Int = 0, val total: Int = 0, val depth: Int = 0, val found: List<FoundLine> = emptyList(), val note: String? = null, val error: String? = null)

data class ChapterUi(
    val chapter: PrepChapter,
    val current: Int,
    val view: PositionView,
    val flipped: Boolean = false,
    val opening: Opening? = null,
    /** Forward was pressed at the end of the chapter: Stockfish's move is played once the search is deep enough. */
    val wantsBest: Boolean = false,
    val verdicts: Map<List<String>, Verdict> = emptyMap(),
    /** The book at the position on the board; null while loading. */
    val book: TheoryView? = null,
    val bookError: String? = null,
    val lookups: LookupsUi = LookupsUi(),
    val explore: ExploreUi = ExploreUi(),
    val positions: Int = 8,
    val section: String? = ChapterSections.BOOK,
    val sheet: ChapterSheet? = null,
    val pgn: String = "",
    val problem: SaveProblem? = null,
) {
    val tree: MoveTree get() = chapter.tree
    val node: MoveNode get() = tree.node(current)
    val path: List<String> get() = tree.uciPath(current)
    val atRoot: Boolean get() = current == MoveTree.ROOT
    val orientation: Side get() = (chapter.side ?: Side.WHITE).let { if (flipped) it.opposite else it }
    val verdict: Verdict? get() = if (atRoot) null else verdicts[path]
    /** The move on the board when Stockfish calls it an error and knows a better one. */
    val mistake: PrepObservation? get() = (verdict as? Verdict.Judged)?.seen?.takeIf { it.classification?.isError == true && it.bestSan != null && it.bestSan != it.san }
    /** The moves that go on from here, main line first. */
    val next: List<MoveNode> get() = node.children.map(tree::node)

    /** Forward has somewhere to go: the chapter, the engine's own line, or a best move to ask for. */
    fun canNext(engine: AnalysisUi, walk: EngineWalkState): Boolean =
        if (walk.away) walk.canNext else node.children.isNotEmpty() || engine.enabled && view.legalMoves.isNotEmpty()
}

enum class Tone { GOOD, WARN, BAD, QUIET }
data class VerdictText(val label: String, val detail: String, val tone: Tone)

/** One short label and one sentence for what happened with a move; never more than Stockfish or the book said. */
fun describe(v: Verdict, san: String): VerdictText = when (v) {
    Verdict.Checking -> VerdictText("Checking", "Stockfish is judging $san…", Tone.QUIET)
    is Verdict.Failed -> VerdictText("Not judged yet", v.message, Tone.QUIET)
    is Verdict.Judged -> {
        val o = v.seen
        val book = o.san in o.bookMoves
        val prepared = o.preparedMoves.filter { it != o.san }
        val better = o.bestSan?.takeIf { it != o.san }?.let { " Stockfish prefers $it." } ?: ""
        val verdict = o.classification
        when {
            verdict != null && verdict.isError -> VerdictText(verdict.label.replaceFirstChar { it.uppercase() }, "$san${verdict.glyph} loses ground.$better", Tone.BAD)
            PrepFlag.REPERTOIRE_DEVIATION in o.flags && prepared.isNotEmpty() ->
                VerdictText(PrepFlag.REPERTOIRE_DEVIATION.label, "You prepared ${prepared.joinToString(" or ")} here." + if (book) " $san is a book move too." else "", Tone.WARN)
            PrepFlag.UNPREPARED_SURPRISE in o.flags -> VerdictText(PrepFlag.UNPREPARED_SURPRISE.label, "$san is new in your preparation. What will you answer?", Tone.WARN)
            book -> VerdictText("Book move", "$san is a known move here.", Tone.GOOD)
            verdict == null -> VerdictText("Not judged yet", "$san is not in the book, and Stockfish has not judged it.", Tone.QUIET)
            else -> VerdictText("Out of the book", "Stockfish calls $san ${if (verdict == Classification.GOOD) "good" else "the ${verdict.label.removeSuffix(" move")} move"}.", Tone.GOOD)
        }
    }
}

/** "1.e4 e5 2.Nf3" for moves played from [fen]. */
fun numbered(sans: List<String>, fen: String = MoveTree.START_FEN): String {
    val parts = fen.split(' ')
    val offset = if (parts.getOrNull(1) == "b") 1 else 0
    val first = parts.getOrNull(5)?.toIntOrNull() ?: 1
    return sans.mapIndexed { i, san ->
        val ply = i + offset
        if (ply % 2 == 0) "${first + ply / 2}.$san" else if (i == 0) "$first…$san" else san
    }.joinToString(" ")
}
