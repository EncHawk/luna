package app.luna.chess.core

import app.luna.chess.core.model.Level
import app.luna.chess.core.model.Side
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Local narrator boundary. The real implementation will run llama.cpp over JNI with a small GGUF model
 * and verify every claim against engine evidence. The fake streams template text token by token.
 */
interface Narrator {
    val status: StateFlow<NarratorStatus>

    /** Streams status, verified claims, text tokens and a final Done (or Error). */
    fun explain(request: ExplainRequest): Flow<NarrationEvent>

    /** The evidence packet (facts and threat probes) the narration is built from. */
    suspend fun evidence(fen: String): EvidencePacket

    // Narrator model library (Settings > Narrator models).
    val models: StateFlow<ModelLibrary>
    suspend fun refreshModels()
    suspend fun runActiveModel(): String
    suspend fun activate(file: String)
    suspend fun delete(file: String)
    suspend fun installFromCatalog(file: String)
    suspend fun listHubRepo(repo: String): HubListing
    suspend fun installFromHub(repo: String, revision: String, path: String)
    suspend fun importLocal(path: String, copy: Boolean)
    suspend fun pauseDownload()
    suspend fun resumeDownload()
    suspend fun cancelDownload()
}

enum class QuestionType { WHY_BEST, WHY_MISTAKE, THREAT, HUMAN_VS_ENGINE, REVIEW_MOVE, SOCRATIC_REVEAL }

data class ExplainRequest(
    val fen: String,
    val type: QuestionType,
    val level: Level,
    val playedUci: String? = null,
    val reviewId: String? = null,
    val ply: Int? = null,
    val socraticHandle: String? = null,
    val rating: Int? = null,
)

data class BoardArrowRef(val from: Int, val to: Int)

data class Claim(
    val id: String,
    val text: String,
    val principle: Boolean = false,
    val squares: List<Int> = emptyList(),
    val arrows: List<BoardArrowRef> = emptyList(),
)

enum class NarratorMode(val label: String) {
    TEMPLATE("Template · no model required"),
    HYBRID("Hybrid · verified sentences with a local model wrapper"),
    MODEL("Model · local verified narration"),
}

sealed interface NarrationEvent {
    data class Status(val message: String) : NarrationEvent
    data class Claims(val claims: List<Claim>) : NarrationEvent
    data class Token(val text: String) : NarrationEvent
    data class Done(val text: String, val mode: NarratorMode) : NarrationEvent
    data class Error(val message: String) : NarrationEvent
}

enum class NarratorState { STOPPED, LOADING, READY, ERROR }

data class NarratorStatus(
    val mode: NarratorMode = NarratorMode.MODEL,
    val modelFile: String? = null,
    val state: NarratorState = NarratorState.STOPPED,
)

data class Fact(val id: String, val type: String, val text: String, val salience: Int)

data class EvidencePacket(
    val phase: String,
    val depth: Int,
    val engine: String,
    val threatBefore: ThreatProbe,
    val threatAfter: ThreatProbe,
    val facts: Map<Side, List<Fact>>,
    val raw: String,
)

data class NarratorModel(
    val file: String,
    val name: String,
    val sizeBytes: Long,
    val quantization: String,
    val architecture: String,
    val contextLength: Int?,
    val license: String,
    val source: String,
    val sha256: String?,
    val active: Boolean = false,
    val reference: Boolean = false,
    val path: String? = null,
    val error: String? = null,
)

data class CatalogModel(
    val file: String,
    val name: String,
    val sizeBytes: Long,
    val quantization: String,
    val license: String,
    val url: String,
)

enum class DownloadState { IDLE, DOWNLOADING, VERIFYING, PAUSED, FAILED, COMPLETE }

data class DownloadStatus(
    val file: String? = null,
    val state: DownloadState = DownloadState.IDLE,
    val bytes: Long = 0,
    val total: Long = 0,
    val bytesPerSecond: Long = 0,
    val etaSeconds: Long? = null,
    val error: String? = null,
)

data class ModelLibrary(
    val directory: String,
    val installed: List<NarratorModel>,
    val catalog: List<CatalogModel>,
    val download: DownloadStatus = DownloadStatus(),
)

data class HubFile(val path: String, val sizeBytes: Long, val sha256: String?)

data class HubListing(val repo: String, val url: String, val license: String, val revision: String, val files: List<HubFile>)
