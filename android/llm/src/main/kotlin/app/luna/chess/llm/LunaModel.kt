package app.luna.chess.llm

import app.luna.chess.core.CatalogModel

/** The one model this app runs: its prompts and checks are written for this fine-tune. */
data class ModelSpec(val file: String, val name: String, val quantization: String, val license: String, val url: String, val sizeBytes: Long, val sha256: String) {
    fun catalogEntry() = CatalogModel(file, name, sizeBytes, quantization, license, url)
}

object LunaModel {
    /** The revision is pinned, so a download interrupted today resumes on the very same bytes next month. */
    private const val REVISION = "12ff2cdd9026badcdbebfedafb9ee09b6679d918"
    private const val FILE = "luna-gemma4-insights-E4B-Q4_K_M.gguf"
    val SPEC = ModelSpec(
        file = FILE, name = "Luna (Gemma 4 E4B)", quantization = "Q4_K_M", license = "Apache-2.0",
        url = "https://huggingface.co/D-Leap07/Luna/resolve/$REVISION/$FILE",
        sizeBytes = 5_302_267_328, sha256 = "5af9a50fb254ce277ce6d5ae73d33b813ddbed0ab9a6f2b10a1aa267db65081f",
    )
}
