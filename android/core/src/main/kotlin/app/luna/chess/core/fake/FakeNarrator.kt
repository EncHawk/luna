package app.luna.chess.core.fake

import app.luna.chess.core.BoardArrowRef
import app.luna.chess.core.CatalogModel
import app.luna.chess.core.Claim
import app.luna.chess.core.DownloadState
import app.luna.chess.core.DownloadStatus
import app.luna.chess.core.EvidencePacket
import app.luna.chess.core.ExplainRequest
import app.luna.chess.core.Fact
import app.luna.chess.core.HubFile
import app.luna.chess.core.HubListing
import app.luna.chess.core.ModelLibrary
import app.luna.chess.core.ModelStore
import app.luna.chess.core.ModelVerification
import app.luna.chess.core.NarrationEvent
import app.luna.chess.core.Narrator
import app.luna.chess.core.NarratorModel
import app.luna.chess.core.NarratorMode
import app.luna.chess.core.NarratorState
import app.luna.chess.core.NarratorStatus
import app.luna.chess.core.QuestionType
import app.luna.chess.core.SettingsStore
import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Piece
import app.luna.chess.core.model.PieceType
import app.luna.chess.core.model.Side
import app.luna.chess.core.model.Squares
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fake narrator and model store: builds template sentences from [FakeBrain] facts and streams them word by
 * word, and simulates the model library (imports, verification, RAM check and downloads).
 */
class FakeNarrator internal constructor(
    private val brain: FakeBrain,
    private val game: FakeChessGame,
    private val settings: SettingsStore,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val stepMillis: Long,
) : Narrator, ModelStore {
    private val _status = MutableStateFlow(NarratorStatus(modelFile = DEFAULT_MODEL.file))
    override val status: StateFlow<NarratorStatus> = _status.asStateFlow()

    private val _models = MutableStateFlow(
        ModelLibrary(
            directory = "/data/user/0/app.luna.chess/files/models",
            installed = listOf(DEFAULT_MODEL),
            catalog = CATALOG,
            ramAvailableBytes = 1_900_000_000,
        ),
    )
    override val models: StateFlow<ModelLibrary> = _models.asStateFlow()
    private var download: Job? = null
    private var pausedAt: Long = 0

    override fun explain(request: ExplainRequest): Flow<NarrationEvent> = flow {
        val mode = settings.settings.value.narratorMode
        _status.update { it.copy(mode = mode) }
        if (mode != NarratorMode.TEMPLATE && _status.value.state != NarratorState.READY) {
            emit(NarrationEvent.Status("Loading local model…"))
            _status.update { it.copy(state = NarratorState.LOADING) }
            delay(stepMillis * 6)
            _status.update { it.copy(state = NarratorState.READY) }
        }
        emit(NarrationEvent.Status("Building evidence…"))
        emit(NarrationEvent.Evidence(evidence(request.fen)))
        val (text, claims) = compose(request)
        emit(NarrationEvent.Claims(claims))
        emit(NarrationEvent.Status("Checking explanation…"))
        val words = text.split(' ')
        words.forEachIndexed { i, w ->
            delay(stepMillis / 2)
            emit(NarrationEvent.Token(if (i == 0) w else " $w"))
        }
        emit(NarrationEvent.PostCheck(passed = true, coverage = if (claims.isEmpty()) null else 1.0))
        emit(NarrationEvent.Done(text, mode, reason = if (mode == NarratorMode.TEMPLATE) "Template mode selected in Settings" else null))
    }.flowOn(dispatcher)

    private fun compose(r: ExplainRequest): Pair<String, List<Claim>> {
        val view = game.view(r.fen)
        val ranked = brain.rank(view.fen)
        val best = ranked.firstOrNull()
        if (best == null) return "${view.statusLabel}. There are no moves left to explain." to emptyList()
        val side = view.turn.label
        val claims = mutableListOf(
            Claim("c1", "${best.move.san} is the engine's first choice (${best.score.label}).", squares = listOf(best.move.to),
                arrows = listOf(BoardArrowRef(best.move.from, best.move.to))),
        )
        val why = when {
            best.move.mate -> "It delivers checkmate."
            best.move.capture -> "It wins material by capturing on ${Squares.name(best.move.to)}."
            best.move.check -> "It gives check and keeps the initiative."
            else -> {
                val piece = view.board[best.move.from]?.type?.name?.lowercase() ?: "piece"
                "It improves the $piece and controls ${Squares.name(best.move.to)}."
            }
        }
        if (best.move.capture) claims += Claim("c2", "${best.move.san} captures on ${Squares.name(best.move.to)}.", squares = listOf(best.move.to))
        claims += Claim("p1", "Before every move, check what your opponent threatens.", principle = true)
        val tip = when (r.level) {
            Level.BEGINNER -> "Tip: count attackers and defenders before you capture."
            Level.INTERMEDIATE -> "Compare it with the second line before you commit."
            Level.ADVANCED -> "The line holds up to the depth searched; deeper resources may still change the evaluation."
        }
        val pv = best.pv.joinToString(" ") { it.san }
        val text = when (r.type) {
            QuestionType.THREAT -> {
                val t = brain.threat(view.fen)
                if (t.real && t.threatMove != null) "If $side passed, the opponent would play ${t.threatMove.san}, with ${t.pvSan.joinToString(" ")}. Deal with that threat first. $tip"
                else "There is no concrete threat against $side right now, so $side can improve freely. ${best.move.san} is a good way to do that."
            }
            QuestionType.WHY_MISTAKE -> {
                val played = r.playedUci?.let { u -> view.legalMoves.firstOrNull { it.uci == u } }
                if (played == null || played.uci == best.move.uci) "The move played matched the engine's first choice, ${best.move.san}. $why"
                else {
                    val loss = brain.winFor(best.score, view.turn) - brain.winFor(ranked.first { it.move.uci == played.uci }.score, view.turn)
                    "${played.san} was played, but ${best.move.san} was stronger by about ${"%.1f".format(java.util.Locale.ROOT, loss.coerceAtLeast(0.0))} expected-score points. $why $tip"
                }
            }
            QuestionType.REVIEW_MOVE -> "At this moment the engine wanted ${best.move.san}. $why The main line runs $pv. $tip"
            QuestionType.SOCRATIC_REVEAL -> "The answer was ${best.move.san}. $why Line: $pv. $tip"
            QuestionType.HUMAN_VS_ENGINE -> "Players around ${r.rating ?: 1500} often choose natural developing moves here, while the engine insists on ${best.move.san}. $why"
            QuestionType.WHY_BEST -> "$side to move. The engine's first choice is ${best.move.san} (${best.score.label}). $why The main line runs $pv. $tip"
        }
        return text to claims
    }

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

    override suspend fun refresh() { delay(stepMillis) }

    override suspend fun runActiveModel(): String {
        _status.update { it.copy(state = NarratorState.LOADING) }
        delay(stepMillis * 6)
        _status.update { it.copy(state = NarratorState.READY) }
        return "ready"
    }

    override suspend fun activate(file: String) {
        val model = _models.value.installed.firstOrNull { it.file == file } ?: throw IllegalArgumentException("No installed model $file")
        require(model.licenseAccepted) { "Accept the ${model.license} before activating ${model.name}" }
        require(model.verification != ModelVerification.CHANGED) { "${model.name} changed since install; verify or re-import it" }
        _models.update { lib -> lib.copy(installed = lib.installed.map { it.copy(active = it.file == file) }) }
        _status.update { it.copy(modelFile = file, state = NarratorState.NONE) }
        settings.update { it.copy(narratorModelFile = file, narratorMode = NarratorMode.MODEL) }
    }

    override suspend fun delete(file: String) {
        require(_models.value.installed.none { it.file == file && it.active }) { "Activate another model before deleting the active one" }
        _models.update { lib -> lib.copy(installed = lib.installed.filterNot { it.file == file }) }
    }

    override suspend fun installFromCatalog(file: String) {
        val entry = CATALOG.first { it.file == file }
        startDownload(entry.file, entry.name, entry.sizeBytes, entry.license, "catalog: ${entry.url}", entry.quantization)
    }

    override suspend fun listHubRepo(repo: String): HubListing {
        delay(stepMillis * 3)
        val clean = repo.removePrefix("https://huggingface.co/").trim('/')
        require(clean.count { it == '/' } == 1) { "Use owner/repository" }
        return HubListing(
            repo = clean, url = "https://huggingface.co/$clean", license = "apache-2.0", revision = "0f3c2a9",
            files = listOf(
                HubFile("${clean.substringAfter('/')}-Q4_K_M.gguf", 268_000_000, "sha256-fake"),
                HubFile("${clean.substringAfter('/')}-Q8_0.gguf", 410_000_000, null),
            ),
        )
    }

    override suspend fun installFromHub(repo: String, revision: String, path: String) {
        startDownload(path, path.removeSuffix(".gguf"), 268_000_000, "apache-2.0", "hf: $repo@$revision", "Q4_K_M")
    }

    override suspend fun acceptLicense(file: String) {
        _models.update { lib -> lib.copy(installed = lib.installed.map { if (it.file == file) it.copy(licenseAccepted = true) else it }) }
    }

    override suspend fun verify(file: String): NarratorModel {
        delay(stepMillis * 2)
        val model = _models.value.installed.firstOrNull { it.file == file } ?: throw IllegalArgumentException("No installed model $file")
        val checked = model.copy(verification = if (model.sha256 != null) ModelVerification.VERIFIED else ModelVerification.UNVERIFIED_SOURCE)
        _models.update { lib -> lib.copy(installed = lib.installed.map { if (it.file == file) checked else it }) }
        return checked
    }

    override suspend fun importLocal(uri: String, displayName: String?) {
        val file = (displayName ?: uri.substringAfterLast('/')).substringAfterLast('/')
        require(file.endsWith(".gguf", ignoreCase = true)) { "Choose a .gguf file" }
        require(_models.value.installed.none { it.file == file }) { "$file is already installed" }
        delay(stepMillis * 4) // copy + SHA-256
        val size = 250_000_000L
        val lfm = file.startsWith("LFM", ignoreCase = true)
        _models.update { lib ->
            lib.copy(installed = lib.installed + NarratorModel(file, file.removeSuffix(".gguf"), size, "unknown", if (lfm) "lfm2" else "unknown", null,
                if (lfm) "LFM Open License v1.0" else "unknown", "local import", "sha256-of-copy", path = "${lib.directory}/$file",
                verification = ModelVerification.UNVERIFIED_SOURCE, ramNeededBytes = ramFor(size), licenseAccepted = !lfm))
        }
    }

    private fun ramFor(size: Long) = (size * 1.3).toLong()

    private fun startDownload(file: String, name: String, size: Long, license: String, source: String, quant: String) {
        require(download?.isActive != true) { "One download at a time" }
        pausedAt = 0
        download = scope.launch(dispatcher) { runDownload(file, name, size, license, source, quant, 0) }
    }

    private suspend fun runDownload(file: String, name: String, size: Long, license: String, source: String, quant: String, from: Long) {
        val step = size / 10
        var bytes = from
        while (bytes < size) {
            _models.update { it.copy(download = DownloadStatus(file, DownloadState.DOWNLOADING, bytes, size, 24L shl 20, (size - bytes) / (24L shl 20))) }
            delay(stepMillis * 3)
            bytes = (bytes + step).coerceAtMost(size)
            pausedAt = bytes
        }
        _models.update { it.copy(download = DownloadStatus(file, DownloadState.VERIFYING, size, size)) }
        delay(stepMillis * 3)
        _models.update { lib ->
            lib.copy(
                installed = lib.installed + NarratorModel(file, name, size, quant, "lfm2", 32_768, license, source, "verified-fake",
                    verification = ModelVerification.VERIFIED, ramNeededBytes = ramFor(size)),
                download = DownloadStatus(file, DownloadState.COMPLETE, size, size),
            )
        }
    }

    override suspend fun pauseDownload() {
        download?.cancel()
        _models.update { it.copy(download = it.download.copy(state = DownloadState.PAUSED, bytesPerSecond = 0, etaSeconds = null)) }
    }

    override suspend fun resumeDownload() {
        val d = _models.value.download
        if (d.state != DownloadState.PAUSED && d.state != DownloadState.FAILED) return
        val file = d.file ?: return
        val entry = CATALOG.firstOrNull { it.file == file }
        download = scope.launch(dispatcher) {
            runDownload(file, entry?.name ?: file, d.total, entry?.license ?: "unknown", entry?.url ?: "resume", entry?.quantization ?: "Q4_K_M", pausedAt)
        }
    }

    override suspend fun cancelDownload() {
        download?.cancel()
        _models.update { it.copy(download = DownloadStatus()) }
    }

    companion object {
        val DEFAULT_MODEL = NarratorModel(
            file = "LFM2.5-350M-Q4_K_M.gguf", name = "LFM2.5 350M", sizeBytes = 229_000_000, quantization = "Q4_K_M",
            architecture = "lfm2", contextLength = 32_768, license = "LFM Open License v1.0", source = "bundled sample",
            sha256 = "fake-sha256", active = true, verification = ModelVerification.VERIFIED, ramNeededBytes = 298_000_000,
        )
        val CATALOG = listOf(
            CatalogModel("LFM2.5-350M-Q4_K_M.gguf", "LFM2.5 350M", 229_000_000, "Q4_K_M", "LFM Open License v1.0", "https://huggingface.co/LiquidAI/LFM2.5-350M-GGUF/resolve/main/LFM2.5-350M-Q4_K_M.gguf"),
            CatalogModel("Qwen3-0.6B-Q4_K_M.gguf", "Qwen3 0.6B", 397_000_000, "Q4_K_M", "Apache-2.0", "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/Qwen3-0.6B-Q4_K_M.gguf"),
            CatalogModel("gemma-3-1b-it-Q4_K_M.gguf", "Gemma 3 1B", 806_000_000, "Q4_K_M", "Gemma Terms of Use", "https://huggingface.co/google/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf"),
        )
    }
}
