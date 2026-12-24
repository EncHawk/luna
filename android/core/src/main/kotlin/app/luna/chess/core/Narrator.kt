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

    /**
     * Streams the desktop SSE events in order: [NarrationEvent.Status], [NarrationEvent.Evidence],
     * [NarrationEvent.Claims], [NarrationEvent.Token]s, [NarrationEvent.PostCheck] and a final
     * [NarrationEvent.Done] (or [NarrationEvent.Error]). Cancelling the collector aborts the request.
     */
    fun explain(request: ExplainRequest): Flow<NarrationEvent>

    /** The evidence packet (facts and threat probes) a narration of this position is built from. */
    suspend fun evidence(fen: String): EvidencePacket
}

/**
 * Narrator model files (Settings → Narrator models). Split from [Narrator] because the real store lives in
 * `:llm` (files, SHA-256, RAM) while the narration pipeline lives in `:coach`.
 *
 * v1 on the phone has no INTERNET permission (SPEC-ANDROID D6): models arrive only through [importLocal]
 * (a SAF document). The download members exist for desktop parity, are hidden behind
 * [Feature.NETWORK] and may throw [UnsupportedOperationException].
 */
interface ModelStore {
    val models: StateFlow<ModelLibrary>
    suspend fun refresh()

    /** Loads the active model now (instead of lazily on the next explanation). Returns the new state label. */
    suspend fun runActiveModel(): String

    /** Makes [file] the active model. Throws when its licence needs acceptance or it fails verification. */
    suspend fun activate(file: String)
    suspend fun acceptLicense(file: String)
    suspend fun delete(file: String)

    /** Recomputes the SHA-256 of an installed file and compares it with the recorded or catalog hash. */
    suspend fun verify(file: String): NarratorModel

    /** Copies a GGUF from a SAF `content://` URI (or a file path in tests) into app storage, then verifies it. */
    suspend fun importLocal(uri: String, displayName: String? = null)

    // ---- Downloads (desktop parity; gated by Feature.NETWORK, unsupported in phone v1) ----
    suspend fun installFromCatalog(file: String)
    suspend fun listHubRepo(repo: String): HubListing
    suspend fun installFromHub(repo: String, revision: String, path: String)
    suspend fun pauseDownload()
    suspend fun resumeDownload()
    suspend fun cancelDownload()
}

enum class QuestionType { WHY_BEST, WHY_MISTAKE, THREAT, HUMAN_VS_ENGINE, REVIEW_MOVE, SOCRATIC_REVEAL }

data class ExplainRequest(
    val fen: String,
    val type: QuestionType,
    val level: Level,
    /** The move in question (the played move for WHY_MISTAKE, the human move for HUMAN_VS_ENGINE). */
    val playedUci: String? = null,
    /** A second move to compare against (the engine move for HUMAN_VS_ENGINE). */
    val secondUci: String? = null,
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

/** The desktop SSE events (`status`, `evidence`, `claims`, `token`, `postcheck`, `done`, `error`). */
sealed interface NarrationEvent {
    data class Status(val message: String) : NarrationEvent
    data class Evidence(val packet: EvidencePacket) : NarrationEvent
    data class Claims(val claims: List<Claim>) : NarrationEvent
    data class Token(val text: String) : NarrationEvent

    /** Final verification of the generated text: [coverage] of claims mentioned, and any flagged sentences. */
    data class PostCheck(val passed: Boolean, val coverage: Double? = null, val flagged: List<String> = emptyList()) : NarrationEvent

    /** [mode] is the mode actually used; [reason] says why it differs from the requested one (e.g. low RAM). */
    data class Done(val text: String, val mode: NarratorMode, val reason: String? = null) : NarrationEvent
    data class Error(val message: String) : NarrationEvent
}

/** Desktop model states: none (not loaded), loading, ready, template (no model; [NarratorStatus.reason] says why). */
enum class NarratorState { NONE, LOADING, READY, TEMPLATE, ERROR }

data class NarratorStatus(
    val mode: NarratorMode = NarratorMode.MODEL,
    val modelFile: String? = null,
    val state: NarratorState = NarratorState.NONE,
    val reason: String? = null,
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
    val verification: ModelVerification = ModelVerification.UNVERIFIED_SOURCE,
    /** Estimated RAM to load the model (file size × 1.3 plus context), when known. */
    val ramNeededBytes: Long? = null,
    /** False until the user accepts a licence that requires it (LFM models). */
    val licenseAccepted: Boolean = true,
)

/** SHA-256 status of an installed file. */
enum class ModelVerification(val label: String) {
    VERIFIED("Verified"),
    UNVERIFIED_SOURCE("Unverified source"),
    CHANGED("Changed since install"),
}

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
    /** Memory the app can use now (ActivityManager.MemoryInfo minus headroom), when known. */
    val ramAvailableBytes: Long? = null,
) {
    /** The RAM check line: null when unknown, true when the model fits. */
    fun fits(model: NarratorModel): Boolean? {
        val need = model.ramNeededBytes ?: return null
        val have = ramAvailableBytes ?: return null
        return need <= have
    }
}

data class HubFile(val path: String, val sizeBytes: Long, val sha256: String?)

data class HubListing(val repo: String, val url: String, val license: String, val revision: String, val files: List<HubFile>)
