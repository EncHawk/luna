import { resolve } from "node:path";
import { createServer } from "node:net";
import { evidencePacketSchema, explainRequestSchema } from "../shared/schemas";
import { LlamaServer } from "../server/narrator/llama-server";
import { selectionSchema } from "../server/narrator/render";
import { draftMessages, PROMPT_VERSION } from "../server/narrator/prompts";
import { factsFor, fenKey, formatGemma4, score, type Example } from "./core";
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
    byKind: Object.fromEntries(["selection"].map(k => [k, { count: rows.filter(r => r.kind === k).length, accepted: rows.filter(r => r.kind === k && r.accepted).length }])) };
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
  const groups = new Map<string, string>(),families=new Map<string,string>();
  for (const [split, rows] of [["train", train], ["val", val], ["test", [...test, ...benchmarks]]] as const) for (const row of rows) {
    if(typeof row.family!=="string"||!row.family)throw new Error("Missing source family");
    if(families.has(row.family)&&families.get(row.family)!==split)throw new Error("Family leakage across splits");
    families.set(row.family,split);
    const key = fenKey(row.request.fen);
    if (groups.has(key) && groups.get(key) !== split) throw new Error("FEN leakage across splits");
    groups.set(key, split);
  }
  const examples = [...test, ...benchmarks];
  if (new Set(examples.map(e => e.id)).size !== examples.length) throw new Error("Duplicate held-out IDs");
  for (const e of examples) {
    evidencePacketSchema.parse(e.packet); explainRequestSchema.parse(e.request);
    if(e.kind!=="selection"||e.chatFormat!=="gemma4")throw new Error("Expected JSON selection example");
    const { context, claims } = factsFor(e.packet, e.request);
    const expected = draftMessages(e.packet, claims, e.request, context);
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
    const generations:Generation[]=[];
    try {
      await runtime.ensureReady(lifecycle.signal);
      const parity=await fetch(`http://127.0.0.1:${runtime.config.NARRATOR_PORT}/apply-template`,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({messages:examples[0]!.messages.slice(0,-1),add_generation_prompt:true}),signal:lifecycle.signal,redirect:"error"});
      if(!parity.ok||(await parity.json()).prompt!==formatGemma4(examples[0]!.messages.slice(0,-1)))throw new Error("GGUF Gemma 4 no-thinking chat template parity failed");
      for(const e of examples){
        const started=performance.now(),{plan,claims,context}=factsFor(e.packet,e.request);let text="",error:string|undefined;
        try{for await(const delta of runtime.generate(draftMessages(e.packet,claims,e.request,context),{maxTokens:256,temperature:.3,jsonSchema:selectionSchema(plan)},AbortSignal.any([lifecycle.signal,AbortSignal.timeout(15000)])))text+=delta;}
        catch(err){lifecycle.signal.throwIfAborted();error=String(err);}
        generations.push({id:e.id,text,elapsedMs:performance.now()-started,...(error?{error}:{})});
        await writeJsonl(resolve(out,"generations.jsonl"),generations);
      }
      const rows=scoreGenerations(examples,generations);
      report={mode:"GGUF structured fact selection",modelHash:runtime.modelHash,version:runtime.version,...summarizeScores(rows),rows,note:"One schema-constrained selection attempt per case. JSON validity is not pedagogical quality; compare selected output with code order. Stored engine evidence reused."};
    } finally { await runtime.close(); lifecycle.close(); }
  }
  const baselines = { note: "Historical tiny-fixture observations supplied with this task; not a quality estimate or a rerun; previous free-text verifier rates are not comparable with JSON selection validity. LFM comparison used installed LFM2.5-350M and LFM2-1.2B; training starts at LFM2-350M.", fixtureCasesAccepted: { lfm350M: "0/3", lfm1_2B: "0/3", gemmaE2BThinkingOff: "2/3" }, rd2: { lfm350M: { narrative: "0/3", wrapper: "0/3", elapsedMs: 23300, reason: "Hallucinated score/material/pawns" }, lfm1_2B: { narrative: "0/3", wrapper: "0/3", elapsedMs: 79000, reason: "Wrong better move, invented captures/pawns and causal claims" }, gemmaThinkingOff: { narrative: "0/3", wrapper: "0/3", elapsedMs: 44000, reason: "246 words >115; neutral wrapper paraphrase outside exact whitelist" } } };
  await atomic(resolve(out, "report.json"), { report, baselines }); console.log(JSON.stringify({ report, baselines }, null, 2));
}
if (import.meta.main) await main();
