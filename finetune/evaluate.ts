import { resolve } from "node:path";
import { createServer } from "node:net";
import { evidencePacketSchema, explainRequestSchema } from "../shared/schemas";
import { Narrator } from "../server/narrator/explain";
import { LlamaServer } from "../server/narrator/llama-server";
import { verificationContext } from "../server/facts/narration";
import { draftMessages, PROMPT_VERSION, wrapperBrief } from "../server/narrator/prompts";
import { factsFor, fenKey, formatLfm2, score, type Example, type Kind } from "./core";
import { args, atomic, integer, interrupts, jsonl, writeJsonl } from "./io";
export interface Generation { id: string; text: string; elapsedMs: number; error?: string }
export function scoreGenerations(examples: Example[], generations: Generation[]) {
  const ids = new Set(examples.map(e => e.id)), byId = new Map<string, Generation>();
  for (const row of generations) {
    if (!ids.has(row.id) || byId.has(row.id)) throw new Error(`Unknown or duplicate generation id: ${row.id}`);
    if (typeof row.text !== "string" || !Number.isFinite(row.elapsedMs) || row.elapsedMs < 0) throw new Error(`Invalid generation: ${row.id}`);
    byId.set(row.id, row);
  }
  return examples.map(e => {
    const row = byId.get(e.id), result = row ? score(row.text, e.packet, e.request, e.kind) : { accepted: false, reasons: ["Missing generation"], words: 0 };
    if (row?.error) { result.accepted = false; result.reasons.push(row.error); }
    return { id: e.id, source: e.source, kind: e.kind, ...result, elapsedMs: row?.elapsedMs ?? null };
  });
}
export function summarizeScores(rows: ReturnType<typeof scoreGenerations>) {
  const times = rows.flatMap(r => r.elapsedMs === null ? [] : [r.elapsedMs]).sort((a, b) => a - b);
  const counts = new Map<string, number>();
  for (const row of rows) for (const reason of row.reasons) counts.set(reason, (counts.get(reason) ?? 0) + 1);
  return { count: rows.length, accepted: rows.filter(r => r.accepted).length, acceptRate: rows.length ? rows.filter(r => r.accepted).length / rows.length : null,
    latencyMs: { p50: times[Math.ceil(times.length * .5) - 1] ?? null, p95: times[Math.ceil(times.length * .95) - 1] ?? null },
    rejectionReasons: Object.fromEntries(counts),
    byKind: Object.fromEntries(["narrative", "wrapper"].map(k => [k, { count: rows.filter(r => r.kind === k).length, accepted: rows.filter(r => r.kind === k && r.accepted).length }])) };
}
async function freePort() {
  const server = createServer();
  return new Promise<number>((ok, fail) => { server.once("error", fail); server.listen(0, "127.0.0.1", () => { const address = server.address(); server.close(error => error ? fail(error) : ok(typeof address === "object" && address ? address.port : 0)); }); });
}
export async function loadHeldOut(data: string) {
  const manifest = await Bun.file(resolve(data, "manifest.json")).json();
  if (manifest.config.promptVersion !== PROMPT_VERSION) throw new Error("Prompt version drift: regenerate dataset with this checkout");
  const train = await jsonl<Example>(resolve(data, "train.jsonl")), val = await jsonl<Example>(resolve(data, "val.jsonl"));
  const test = await jsonl<Example>(resolve(data, "test.jsonl")), benchmarks = await jsonl<Example>(resolve(data, "benchmarks.jsonl"));
  const groups = new Map<string, string>();
  for (const [split, rows] of [["train", train], ["val", val], ["test", [...test, ...benchmarks]]] as const) for (const row of rows) {
    const key = fenKey(row.request.fen);
    if (groups.has(key) && groups.get(key) !== split) throw new Error("FEN leakage across splits");
    groups.set(key, split);
  }
  const examples = [...test, ...benchmarks];
  if (new Set(examples.map(e => e.id)).size !== examples.length) throw new Error("Duplicate held-out IDs");
  for (const e of examples) {
    evidencePacketSchema.parse(e.packet); explainRequestSchema.parse(e.request);
    const { context, claims } = factsFor(e.packet, e.request);
    const expected = draftMessages(e.packet, claims, e.request, context, e.kind === "wrapper");
    if (JSON.stringify(e.messages.slice(0, -1)) !== JSON.stringify(expected)) throw new Error("Runtime prompt drift");
    if (e.request.fen !== e.packet.position.fen || !score(e.messages.at(-1)!.content, e.packet, e.request, e.kind).accepted) throw new Error("Invalid held-out evidence or target");
  }
  return examples;
}
async function main() {
  const a = args({ data: { type: "string" }, generations: { type: "string" }, model: { type: "string" }, out: { type: "string" }, limit: { type: "string" }, "llama-server": { type: "string" }, threads: { type: "string" }, "gpu-layers": { type: "string" } });
  if (!a.data || !a.out || !!a.generations === !!a.model) throw new Error("Use --data DIR --out DIR and exactly one of --generations FILE or --model GGUF");
  const all = await loadHeldOut(resolve(String(a.data)));
  // --limit applies to held-out dataset rows; always retain all three benchmark cases.
  const examples = [...all.filter(e => e.source !== "benchmark").slice(0, integer(a.limit, 100000, 0)), ...all.filter(e => e.source === "benchmark")];
  const out = resolve(String(a.out));
  let report: unknown;
  if (a.generations) {
    const rows = scoreGenerations(examples, await jsonl<Generation>(String(a.generations)));
    report = { mode: "offline", ...summarizeScores(rows), rows };
  } else {
    const lifecycle = interrupts(), runtime = new LlamaServer({ LLAMA_SERVER_PATH: String(a["llama-server"] ?? process.env.LLAMA_SERVER_PATH ?? "llama-server"), NARRATOR_MODEL_PATH: resolve(String(a.model)), NARRATOR_CTX: 8192, NARRATOR_THREADS: integer(a.threads, 1, 1, 32), NARRATOR_GPU_LAYERS: integer(a["gpu-layers"], 0, 0, 999), NARRATOR_PORT: await freePort(), NARRATOR_IDLE_MINUTES: 30 });
    const attempts: (Generation & { exampleId: string; kind: Kind; source: string; accepted: boolean; reasons: string[] })[] = [], completed: unknown[] = [];
    try {
      await runtime.ensureReady(lifecycle.signal);
      const parity = await fetch(`http://127.0.0.1:${runtime.config.NARRATOR_PORT}/apply-template`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ messages: examples[0]!.messages.slice(0, -1), add_generation_prompt: true }), signal: lifecycle.signal, redirect: "error" });
      if (!parity.ok || (await parity.json()).prompt !== formatLfm2(examples[0]!.messages.slice(0, -1))) throw new Error("GGUF llama-server template parity failed; use a recent llama.cpp and the exported LFM2 template");
      for (const e of examples) {
        const started = performance.now();
        // Observe raw drafts; production narrator still decides retries, wrapper and fallback.
        const observed = { get state() { return runtime.state; }, get modelHash() { return runtime.modelHash; }, get loadMs() { return runtime.loadMs; }, get peakMemoryBytes() { return runtime.peakMemoryBytes; }, ensureReady: runtime.ensureReady.bind(runtime), stop: runtime.stop.bind(runtime), async *generate(messages: Parameters<typeof runtime.generate>[0], options: Parameters<typeof runtime.generate>[1], signal: AbortSignal) {
          const kind: Kind = messages.at(-1)?.content === wrapperBrief ? "wrapper" : "narrative";
          const begin = performance.now(); let text = "", error = "";
          try { for await (const delta of runtime.generate(messages, options, signal)) { text += delta; yield delta; } }
          catch (err) { error = String(err); throw err; }
          finally { const checked = score(text, e.packet, e.request, kind); attempts.push({ id: `${e.id}:${attempts.length}`, exampleId: e.id, source: e.source, kind, text, elapsedMs: performance.now() - begin, accepted: !error && checked.accepted, reasons: [...checked.reasons, ...(error ? [error] : [])] }); }
        } };
        if (e.kind === "wrapper") {
          const { claims, context } = factsFor(e.packet, e.request);
          try { for await (const _ of observed.generate(draftMessages(e.packet, claims, e.request, context, true), { maxTokens: 80, temperature: .3 }, AbortSignal.any([lifecycle.signal, AbortSignal.timeout(45000)]))) {} } catch { lifecycle.signal.throwIfAborted(); }
        } else {
          const narrator = new Narrator({ NARRATOR_MODE: "model", NARRATOR_MAX_TOKENS: 640, NARRATOR_TEMPERATURE: .3 }, observed, verificationContext);
          for await (const event of narrator.explain(e.packet, e.request, lifecycle.signal)) if (event.event === "done") completed.push({ id: e.id, source: e.source, mode: event.data.mode, elapsedMs: performance.now() - started, finalText: event.data.text });
        }
        await writeJsonl(resolve(out, "attempts.jsonl"), attempts);
      }
      report = { mode: "GGUF production pipeline", modelHash: runtime.modelHash, version: runtime.version,
        ...summarizeScores(attempts.map(a => ({ ...a, words: a.text.trim().split(/\s+/).length }))), completed,
        note: "Attempts include retries; completed mode=model/hybrid records acceptance per case. Template fallback is never a model success. Engine time excluded; stored evidence reused." };
    } finally { await runtime.close(); lifecycle.close(); }
  }
  const baselines = { note: "Historical tiny-fixture observations supplied with this task; not a quality estimate or a rerun. LFM comparison used installed LFM2.5-350M and LFM2-1.2B; training starts at LFM2-350M.", fixtureCasesAccepted: { lfm350M: "0/3", lfm1_2B: "0/3", gemmaE2BThinkingOff: "2/3" }, rd2: { lfm350M: { narrative: "0/3", wrapper: "0/3", elapsedMs: 23300, reason: "Hallucinated score/material/pawns" }, lfm1_2B: { narrative: "0/3", wrapper: "0/3", elapsedMs: 79000, reason: "Wrong better move, invented captures/pawns and causal claims" }, gemmaThinkingOff: { narrative: "0/3", wrapper: "0/3", elapsedMs: 44000, reason: "246 words >115; neutral wrapper paraphrase outside exact whitelist" } } };
  await atomic(resolve(out, "report.json"), { report, baselines }); console.log(JSON.stringify({ report, baselines }, null, 2));
}
if (import.meta.main) await main();
