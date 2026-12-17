import { cpus, platform, totalmem } from "node:os";
import { dirname, resolve } from "node:path";
import { explainRequestSchema, evidencePacketSchema } from "../shared/schemas";
import type { EvidencePacket, ExplainRequest, NarrationEvent, NarrationMetrics, NarratorMode } from "../shared/types";
import { loadConfig } from "../server/config";
import { Position } from "../server/chess/position";
import { EnginePool } from "../server/engine/pool";
import { UciProcess } from "../server/engine/uci-process";
import { Analyzer } from "../server/engine/analyze";
import { evidenceFor } from "../server/http/handlers/evidence";
import { verificationContext } from "../server/facts/narration";
import { Narrator } from "../server/narrator/explain";
import { LlamaServer } from "../server/narrator/llama-server";
import { levels, wordCount } from "../server/narrator/levels";
import { readManifest } from "../server/narrator/models";
import corpus from "../tests/fixtures/narration-cases.json";

export interface EvalRecord { level: ExplainRequest["level"]; text: string; mode: NarratorMode; cached: boolean; postcheckOk: boolean; metrics: NarrationMetrics }
const percentile = (values: number[], p: number) => values.length ? [...values].sort((a, b) => a - b)[Math.ceil(values.length * p) - 1]! : null;
const mean = (values: number[]) => values.length ? values.reduce((a, b) => a + b, 0) / values.length : null;
const distribution = (values: number[]) => ({ p50: percentile(values, .5), p95: percentile(values, .95) });
export function summarize(records: EvalRecord[], realRun: boolean, mode: NarratorMode) {
  const count = records.length, selected = records.reduce((n, r) => n + r.metrics.selected, 0), verified = records.reduce((n, r) => n + r.metrics.verified, 0);
  const healthy = records.filter(r => r.metrics.healthy);
  const precision = selected ? verified / selected : 0, flags = count ? records.filter(r => r.metrics.rawFlagged || !r.postcheckOk).length / count : 1;
  const coverage = count ? records.filter(r => r.metrics.coverage).length / count : 0;
  const length = count ? records.filter(r => wordCount(r.text) <= levels[r.level].words && wordCount(r.text) > 0).length / count : 0;
  const fallbacks = healthy.length ? healthy.filter(r => r.mode === "template").length / healthy.length : null;
  const ttft = distribution(healthy.flatMap(r => r.metrics.firstTokenMs === null ? [] : [Math.max(0, r.metrics.firstTokenMs - r.metrics.loadMs)]));
  const done = distribution(healthy.map(r => r.metrics.elapsedMs));
  const coldLoadMs = Math.max(0, ...records.map(r => r.metrics.loadMs));
  const checks = {
    claimPrecision: precision >= .9, postcheckFlagRate: flags <= .02, coverage: coverage >= .7,
    lengthCompliance: length === 1, healthyTemplateFallback: fallbacks === 0,
    warmFirstToken: ttft.p95 !== null && ttft.p95 < 2000,
    explanationTime: done.p95 !== null && done.p95 < 10000,
    coldLoad: coldLoadMs > 0 && coldLoadMs < 30000,
    completeRealRun: realRun && count === 200 && healthy.length === count && records.every(r => !r.cached),
    telemetry: healthy.length > 0 && healthy.every(r => r.metrics.completionTokens > 0 && r.metrics.peakMemoryBytes !== null),
  };
  return { count, requestedMode: mode, acceptance: mode !== "template" && Object.values(checks).every(Boolean), checks,
    claimPrecision: precision, postcheckFlagRate: flags, coverage, lengthCompliance: length, healthyTemplateFallbackRate: fallbacks,
    healthyCount: healthy.length, modeCounts: Object.fromEntries(["model", "hybrid", "template"].map(mode => [mode, records.filter(r => r.mode === mode).length])),
    firstTokenMs: ttft, approvedFirstTokenMs: done, doneMs: done, tokensPerSecond: distribution(healthy.flatMap(r => r.metrics.tokensPerSecond === null ? [] : [r.metrics.tokensPerSecond])), coldLoadMs,
    meanPeakMemoryBytes: mean(healthy.flatMap(r => r.metrics.peakMemoryBytes === null ? [] : [r.metrics.peakMemoryBytes])), meanTokensPerExplanation: mean(healthy.map(r => r.metrics.completionTokens)),
    note: "Engine time excluded. TTFT is upstream; checked prose is buffered before UI tokens. Coverage conservatively requires a rendered top-fact sentence. Time gate uses all explanations (stricter than the 120-token target). Fixture packets never satisfy real acceptance.",
  };
}
export async function runEvaluation() {
  const args = process.argv.slice(2), fixtureMode = args.includes("--fixture-packets"), config = loadConfig();
  const candidateArg = args.indexOf("--model"), name = candidateArg < 0 ? undefined : args[candidateArg + 1];
  const entries = await readManifest(), entry = entries.find(e => e.name === name || e.file === name || resolve("models", e.file) === resolve(config.NARRATOR_MODEL_PATH));
  if (name && !entry) throw new Error("Unknown candidate model");
  const runtime = new LlamaServer({ ...config, ...(entry ? { NARRATOR_MODEL_PATH: resolve(dirname(config.NARRATOR_MODEL_PATH), entry.file) } : {}) });
  const pool = new EnginePool([new UciProcess(config.STOCKFISH_PATH, { threads: 1, hashMb: config.ENGINE_HASH_MB, timeoutMs: config.ENGINE_TIMEOUT_MS })]);
  const analyzer = new Analyzer(pool, undefined, { depth: config.DEFAULT_DEPTH, multipv: config.DEFAULT_MULTIPV });
  const work: { request: ExplainRequest; packet?: EvidencePacket }[] = [];
  const records: EvalRecord[] = [];
  try {
    if (fixtureMode) {
      for await (const file of new Bun.Glob("*.json").scan({ cwd: new URL("../tests/fixtures/evidence/", import.meta.url).pathname })) {
        const packet = evidencePacketSchema.parse(await Bun.file(new URL(`../tests/fixtures/evidence/${file}`, import.meta.url)).json());
        for (const level of ["beginner", "intermediate", "advanced"] as const) work.push({ packet, request: { fen: packet.position.fen, type: packet.playedMove ? "why_mistake" : "why_best", level } });
      }
    } else {
      await pool.start();
      if (!pool.name?.startsWith("Stockfish ") || !pool.version || Number(pool.version.split(".")[0]) < 16) throw new Error("Acceptance requires real Stockfish 16+; fake engines are smoke-test only");
      for (const c of corpus) {
        const { id: _, ...request } = c;
        const parsed = explainRequestSchema.parse(request) as ExplainRequest;
        const p = Position.fromStrictFen(parsed.fen); if (parsed.move) p.play(parsed.move);
        work.push({ request: parsed });
      }
    }
    for (const item of work) {
      const signal = new AbortController().signal;
      const packet = item.packet ?? await evidenceFor(item.request, analyzer, signal);
      // Separate caches ensure every position measures generation rather than a cache lookup.
      const narrator = new Narrator(config, runtime, verificationContext);
      let done: Extract<NarrationEvent, { event: "done" }> | undefined, postcheckOk = false;
      for await (const event of narrator.explain(packet, item.request, signal)) {
        if (event.event === "postcheck") postcheckOk = event.data.ok;
        if (event.event === "done") done = event;
      }
      if (!done) throw new Error("Narration ended without done");
      records.push({ ...done.data, level: item.request.level, postcheckOk });
    }
    const summary = summarize(records, !fixtureMode && !!entry, config.NARRATOR_MODE);
    const report = { machine: { platform: platform(), cpu: cpus()[0]?.model, cores: cpus().length, memoryBytes: totalmem(), bun: Bun.version },
      model: entry ?? null, modelHash: runtime.modelHash, llamaVersion: runtime.version,
      settings: { depth: config.DEFAULT_DEPTH, multipv: config.DEFAULT_MULTIPV, ctx: config.NARRATOR_CTX, threads: config.NARRATOR_THREADS, gpuLayers: config.NARRATOR_GPU_LAYERS, maxTokens: config.NARRATOR_MAX_TOKENS, temperature: config.NARRATOR_TEMPERATURE },
      evidence: fixtureMode ? "15 synthetic golden packets × 3 levels" : "200 real-engine cases", ...summary };
    console.log(JSON.stringify(report, null, 2));
    const templatePass = summary.checks.claimPrecision && summary.checks.postcheckFlagRate && summary.checks.coverage && summary.checks.lengthCompliance;
    return fixtureMode && config.NARRATOR_MODE === "template" ? templatePass ? 0 : 1 : summary.acceptance ? 0 : 1;
  } finally { await runtime.close(); await pool.kill(); }
}
if (import.meta.main) {
  try { process.exitCode = await runEvaluation(); }
  catch (error) { console.error(`Narration evaluation blocked: ${String(error)}. No acceptance result. Use --fixture-packets for offline smoke tests.`); process.exitCode = 1; }
}
