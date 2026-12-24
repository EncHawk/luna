package app.luna.chess.llm

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Debug-only A8 benchmark (tools/device-llm-bench.sh). Extras (all optional):
 *
 *   model     absolute path of the GGUF (default files/models/LFM2.5-350M-Q4_K_M.gguf)
 *   briefs    JSON {"briefs":[{"name","messages":[{"role","content"}]}]} (default files/bench/briefs.json)
 *   out       result path (default files/bench/result.json)
 *   maxTokens tokens per brief (default 150)
 *   threads   override the performance-core count
 *
 * Writes the report JSON, then logs "LUNA_BENCH_DONE <path>" (or "LUNA_BENCH_FAILED <message>") with tag LunaBench.
 */
class LlmBenchActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var view: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply { setPadding(32, 32, 32, 32); textSize = 12f }
        setContentView(ScrollView(this).apply { addView(view) })

        val files = filesDir
        val model = File(intent.getStringExtra("model") ?: File(files, "models/LFM2.5-350M-Q4_K_M.gguf").path)
        val briefsFile = File(intent.getStringExtra("briefs") ?: File(files, "bench/briefs.json").path)
        val out = File(intent.getStringExtra("out") ?: File(files, "bench/result.json").path)
        val maxTokens = intent.getIntExtra("maxTokens", 150)
        val probe = DeviceProbe(this)
        val threads = intent.getIntExtra("threads", 0).takeIf { it > 0 } ?: probe.narratorThreads()

        scope.launch {
            try {
                val report = withContext(Dispatchers.Default) {
                    val briefs = parseBriefs(briefsFile.readText())
                    show("model ${model.name} (${model.length() / 1_048_576} MB), ${briefs.size} briefs, $threads threads")
                    val gate = probe.gateInputs(model, verified = true, userChoseTemplate = false)
                    val decision = LlmGate.decide(gate)
                    check(decision.useModel) { "gate refused: ${decision.reason} ${decision.message}" }
                    val config = LlamaConfig(modelPath = model.path, nThreads = threads)
                    LlmBenchmark(JniLlm, config, { probe.gateInputs(model, true, false) }, maxTokens, ::show)
                        .run(briefs)
                }
                out.parentFile?.mkdirs()
                out.writeText(report.toJson().toString())
                show("done: ${out.path}")
                Log.i(TAG, "LUNA_BENCH_DONE ${out.path}")
            } catch (e: Throwable) {
                show("FAILED: $e")
                Log.e(TAG, "LUNA_BENCH_FAILED ${e.message}", e)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(line: String) {
        Log.i(TAG, line)
        runOnUiThread { view.append(line + "\n") }
    }

    private companion object {
        const val TAG = "LunaBench"

        fun parseBriefs(json: String): List<BenchBrief> {
            val arr = JSONObject(json).getJSONArray("briefs")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val ms = o.getJSONArray("messages")
                BenchBrief(o.getString("name"), (0 until ms.length()).map { j ->
                    val m = ms.getJSONObject(j)
                    ChatMessage(ChatRole.entries.first { it.wire == m.getString("role") }, m.getString("content"))
                })
            }
        }
    }
}
