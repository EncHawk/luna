package app.luna.chess.core

import app.luna.chess.core.model.GameStatus
import app.luna.chess.core.model.Line
import app.luna.chess.core.model.Move
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Engine boundary. The real implementation will drive Stockfish through the NDK (and lc0/Maia for the
 * human-move model); until then [app.luna.chess.core.fake.FakeEngineAnalysis] produces plausible lines.
 */
interface EngineAnalysis {
    val status: StateFlow<EngineStatus>

    /**
     * Streams progressive updates (one per completed depth) and ends with one update whose
     * [AnalysisUpdate.final] is true. Scores are from White's point of view. Cancelling the collector
     * stops the search (the real engine sends `stop`).
     */
    fun analyze(fen: String, depth: Int, multiPv: Int): Flow<AnalysisUpdate>

    /** Null-move threat probe for the side to move: what would the opponent do if it passed? */
    suspend fun threat(fen: String): ThreatProbe

    /**
     * Human (Maia) move probabilities at a rating. Only meaningful when [EngineStatus.maiaAvailable]; the
     * v1 phone build has no lc0/Maia (SPEC-ANDROID D8) and the screens hide the section then.
     */
    suspend fun humanMoves(fen: String, rating: Int): HumanLike

    /**
     * Play mode: the engine's move at [strength] (`UCI_LimitStrength` + `UCI_Elo`, or `Skill Level`, with
     * `go movetime` and Threads 1), or Maia's move when [PlayStrength.maia] is set. Null when the game is over.
     * Must not touch the analysis cache. [history] holds the earlier positions of the game, oldest first.
     */
    suspend fun bestMove(fen: String, strength: PlayStrength, history: List<String> = emptyList()): Move?
}

/**
 * Play-mode opponent. At most one of [elo] (Stockfish allows 1320–3190), [skill] (`Skill Level` 0–20) or [maia]
 * (a Maia network's rating) is set; none is Stockfish at full strength. [movetimeMs] is Stockfish's think time per
 * move (300–1000 ms); Maia does not search.
 */
data class PlayStrength(val label: String, val elo: Int? = null, val skill: Int? = null, val movetimeMs: Int = 500, val maia: Int? = null) {
    init {
        require(listOfNotNull(elo, skill, maia).size <= 1) { "Set only one of elo, skill and maia" }
        require(maia == null || maia in MAIA_RATINGS) { "Maia must be one of $MAIA_RATINGS" }
        require(elo == null || elo in ELO_RANGE) { "Elo must be in $ELO_RANGE" }
        require(skill == null || skill in SKILL_RANGE) { "Skill must be in $SKILL_RANGE" }
        require(movetimeMs in MOVETIME_RANGE) { "Move time must be in $MOVETIME_RANGE ms" }
    }

    /** A rough rating for display and for fakes. */
    val approxRating: Int get() = elo ?: maia ?: skill?.let { 800 + it * 25 } ?: 3200

    /** Who the player sits across from. */
    val opponent: String get() = if (maia != null) label else "Luna · $label"

    companion object {
        val MAIA_RATINGS = listOf(1100, 1300, 1500, 1700, 1900)
        val ELO_RANGE = 1320..3190
        val SKILL_RANGE = 0..20
        val MOVETIME_RANGE = 300..1000

        /** Every opponent. Settings store the index, so new ones go at the end; [GROUPS] has the order on screen. */
        val LADDER = listOf(
            PlayStrength("Level 1", skill = 0, movetimeMs = 300),
            PlayStrength("Level 2", skill = 4, movetimeMs = 300),
            PlayStrength("Level 3", skill = 8, movetimeMs = 400),
            PlayStrength("Level 4", skill = 12, movetimeMs = 400),
            PlayStrength("Elo 1400", elo = 1400, movetimeMs = 500),
            PlayStrength("Elo 1700", elo = 1700, movetimeMs = 500),
            PlayStrength("Elo 2000", elo = 2000, movetimeMs = 600),
            PlayStrength("Elo 2400", elo = 2400, movetimeMs = 800),
            PlayStrength("Full strength", movetimeMs = 1000),
            PlayStrength("Level 5", skill = 14, movetimeMs = 500),
            PlayStrength("Level 6", skill = 16, movetimeMs = 600),
            PlayStrength("Level 7", skill = 18, movetimeMs = 700),
            PlayStrength("Level 8", skill = 19, movetimeMs = 800),
        ) + MAIA_RATINGS.map { PlayStrength("Maia $it", maia = it) }

        val FULL = LADDER.first { it.elo == null && it.skill == null && it.maia == null }

        /** The Play screen's selector: a heading and [LADDER] indices, weakest first. */
        val GROUPS: List<Pair<String, List<Int>>> = listOf(
            "Stockfish levels" to LADDER.indices.filter { LADDER[it].skill != null },
            "Stockfish by rating" to LADDER.indices.filter { LADDER[it].elo != null || LADDER[it] == FULL },
            "Maia · plays like a person" to LADDER.indices.filter { LADDER[it].maia != null },
        )
        const val DEFAULT_LEVEL = 3
    }
}

enum class EngineState { READY, SEARCHING, OFFLINE }

data class EngineStatus(
    val name: String = "Stockfish",
    /** Engine version string (shown in Settings → Engine and the About screen), e.g. "Stockfish 17.1". */
    val version: String? = null,
    val state: EngineState = EngineState.READY,
    val busy: Int = 0,
    val poolSize: Int = 1,
    val depth: Int = 0,
    val maiaAvailable: Boolean = true,
    val maiaRatings: List<Int> = listOf(1100, 1300, 1500, 1700, 1900),
    val error: String? = null,
)

data class AnalysisUpdate(
    val depth: Int,
    val lines: List<Line>,
    val nps: Long,
    val terminal: GameStatus? = null,
    /** True on the last update of a search (target depth reached or the position is terminal). */
    val final: Boolean = false,
)

data class ThreatProbe(
    val real: Boolean,
    val threatMove: Move? = null,
    val pvSan: List<String> = emptyList(),
    val skippedReason: String? = null,
    val after: Boolean = false,
) {
    val summary: String
        get() = "${if (after) "Move’s follow-up" else "Opponent’s threat"}: " + when {
            skippedReason != null -> "Skipped (${skippedReason.replace('_', ' ')})"
            real && threatMove != null -> "${threatMove.san} · ${pvSan.joinToString(" ")}"
            else -> "No qualifying threat"
        }
}

data class HumanMove(val move: Move, val probability: Double)

data class HumanLike(
    val rating: Int,
    val moves: List<HumanMove>,
    val engineBest: Move?,
    val hardToFind: Boolean,
    val popularMistake: Boolean,
)
