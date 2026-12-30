package app.luna.chess.core.fake

import app.luna.chess.core.CatalogModel
import app.luna.chess.core.EvidencePacket
import app.luna.chess.core.Fact
import app.luna.chess.core.Luna
import app.luna.chess.core.LunaCheck
import app.luna.chess.core.LunaEvent
import app.luna.chess.core.LunaModelState
import app.luna.chess.core.LunaMoveLink
import app.luna.chess.core.LunaRequest
import app.luna.chess.core.LunaState
import app.luna.chess.core.LunaStatus
import app.luna.chess.core.LunaToolUse
import app.luna.chess.core.ModelState
import app.luna.chess.core.ModelStore
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Stand-in for Luna in previews and view-model tests: a short sentence about the fake engine's best move. */
class FakeLunaCoach internal constructor(
    private val brain: FakeBrain,
    private val game: FakeChessGame,
    private val dispatcher: CoroutineDispatcher,
    private val stepMillis: Long,
) : Luna {
    private val _status = MutableStateFlow(LunaStatus())
    override val status: StateFlow<LunaStatus> = _status.asStateFlow()
    /** Every question asked, for tests. */
    val requests = mutableListOf<LunaRequest>()

    override fun talk(request: LunaRequest): Flow<LunaEvent> = flow {
        requests += request
        if (_status.value.state != LunaState.READY) {
            emit(LunaEvent.Status("Waking Luna…"))
            _status.value = LunaStatus(LunaState.LOADING)
            delay(stepMillis * 4)
            _status.value = LunaStatus(LunaState.READY)
        }
        val best = brain.rank(request.fen).firstOrNull() ?: throw IllegalStateException("The game is over in that position, so there is nothing left to explain")
        emit(LunaEvent.Brief("the position is roughly equal", best.move.san))
        val question = request.history.lastOrNull()?.text
        if (question != null && best.move.san in question) emit(LunaEvent.Tool(LunaToolUse(best.move.san)))
        val lead = if (question == null) "The move to look at is " else "Because of the pieces around it, play "
        val text = "$lead${best.move.san}. It is the engine's first choice."
        for (word in text.split(" ")) { delay(stepMillis / 2); emit(LunaEvent.Token("$word ")) }
        val link = LunaMoveLink(lead.length, lead.length + best.move.san.length, best.move.san, request.fen, best.pv.map { it.uci }, best.pv.map { it.san })
        val repeat = request.history.any { !it.fromPlayer && it.text == text }
        emit(LunaEvent.Done(text, listOf(link), LunaCheck(true), repeat))
    }.flowOn(dispatcher)

    override suspend fun sleep() { _status.value = LunaStatus() }

    override suspend fun evidence(fen: String): EvidencePacket = withContext(dispatcher) {
        delay(stepMillis * 3)
        val view = game.view(fen)
        val p = Rules.parse(view.fen)
        val facts = Side.entries.associateWith { side ->
            val list = mutableListOf<Fact>()
            for (sq in 0 until 64) {
                val pc = view.board[sq] ?: continue
                if (pc.side != side || pc.type == PieceType.KING) continue
                if (Rules.attacked(p, sq, side.opposite) && !Rules.attacked(p, sq, side)) {
                    list += Fact("${side.fenChar}-hang-${Squares.name(sq)}", "hanging", "The ${pc.type.name.lowercase()} on ${Squares.name(sq)} is attacked and undefended.", 80)
                }
            }
            val m = if (side == Side.WHITE) view.material.white else view.material.black
            list += Fact("${side.fenChar}-material", "material", "${side.label} has $m points of material.", 40)
            val king = view.board.indexOf(Piece(side, PieceType.KING))
            if (Rules.attacked(p, king, side.opposite)) list += Fact("${side.fenChar}-king", "king_safety", "${side.label}'s king is in check.", 90)
            list
        }
        val total = view.material.white + view.material.black
        val phase = when { total > 62 -> "opening"; total > 30 -> "middlegame"; else -> "endgame" }
        val before = brain.threat(view.fen)
        val best = brain.rank(view.fen).firstOrNull()
        val afterProbe = best?.let { b -> Rules.apply(p, b.move).toFen().let { f -> brain.threat(f).copy(after = true) } }
            ?: before.copy(after = true, real = false, threatMove = null, pvSan = emptyList())
        val raw = buildString {
            append("{\n  \"fen\": \"${view.fen}\",\n  \"phase\": \"$phase\",\n  \"depth\": 14,\n")
            append("  \"facts\": {\n")
            facts.entries.forEachIndexed { i, (side, list) ->
                append("    \"${side.fenChar}\": [${list.joinToString(", ") { "\"${it.id}\"" }}]${if (i == 0) "," else ""}\n")
            }
            append("  },\n  \"threatBefore\": \"${before.summary}\"\n}")
        }
        EvidencePacket(phase, 14, "Stockfish (fake)", before, afterProbe, facts, raw)
    }
}

/** Stand-in for the model file: a download that finishes in ten steps unless paused. */
class FakeModelStore(private val stepMillis: Long, initial: ModelState = ModelState.READY) : ModelStore {
    private val _model = MutableStateFlow(LunaModelState(INFO, initial, directory = "/files/models"))
    override val model: StateFlow<LunaModelState> = _model.asStateFlow()

    override suspend fun refresh() = Unit
    override suspend fun download(allowMetered: Boolean) {
        if (_model.value.state == ModelState.READY) return
        _model.update { it.copy(state = ModelState.DOWNLOADING, allowMetered = allowMetered, message = null) }
        while (_model.value.state == ModelState.DOWNLOADING && _model.value.bytes < INFO.sizeBytes) {
            delay(stepMillis)
            _model.update { it.copy(bytes = minOf(INFO.sizeBytes, it.bytes + INFO.sizeBytes / 10), bytesPerSecond = 20_000_000) }
        }
        if (_model.value.state == ModelState.DOWNLOADING) _model.update { it.copy(state = ModelState.READY) }
    }
    override suspend fun pause() = _model.update { it.copy(state = ModelState.PAUSED, bytesPerSecond = 0) }
    override suspend fun discardDownload() = _model.update { it.copy(state = ModelState.MISSING, bytes = 0) }
    override suspend fun importLocal(uri: String) = _model.update { it.copy(state = ModelState.READY) }
    override suspend fun verify() = _model.value.state == ModelState.READY
    override suspend fun delete() = _model.update { it.copy(state = ModelState.MISSING, bytes = 0) }

    companion object {
        val INFO = CatalogModel("luna.gguf", "Luna (preview)", 5_300_000_000, "Q4_K_M", "Apache-2.0", "https://example.invalid/luna.gguf")
    }
}
