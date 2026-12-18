import { resolve } from "node:path";
import { args, atomic, jsonl, writeJsonl } from "../../io";
import { assertDirectLocalRequests, type ChatMessage } from "../../../server/narrator/client";
import { installedOllama, OLLAMA_ORIGIN } from "../../../server/narrator/ollama";
import type { InsightExample } from "../generate";
import { analyseFromFeatures, ANALYSE_TOOL, BENCH_VERSION, buildCases, caseSetHash, SIZES, SUITES, type Case, type Suite } from "./cases";
import { compare, score, summarize, type Outcome, type Result } from "./score";

/**
 * Luna's benchmark: the yardstick for "did this training run work?". Runs a local Ollama model on
 * the held-out test split (no engines, no network) and scores it with deterministic rules only:
 *   insight   the trained task, judged by the dataset checker
 *   lines     reading paired engine lines (whose move is whose)
 *   followup  answering a question after its own insight, without repeating it
 *   tools     asking the engine (analyse tool) about a move before talking about it
 * Usage: bun run eval:luna -- --model luna [--quick] [--suites insight,lines] [--baseline <report.json>]
 */
interface Turn { role: string; content: string; tool_calls?: { function: { name: string; arguments: Record<string, unknown> } }[]; tool_name?: string }
const MAX_TOKENS: Record<Suite, number> = { insight: 320, lines: 60, followup: 220, tools: 220 };

async function chat(model: string, messages: Turn[], suite: Suite, signal: AbortSignal) {
  assertDirectLocalRequests();
  const response = await fetch(`${OLLAMA_ORIGIN}/api/chat`, { method: "POST", signal, redirect: "error", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ model, messages, stream: false, think: false, keep_alive: "5m", ...(suite === "tools" || suite === "followup" ? { tools: [ANALYSE_TOOL] } : {}),
      // Greedy and seeded: the same model on the same cases gives the same answers.
      options: { temperature: 0, seed: 0, num_ctx: 8192, num_predict: MAX_TOKENS[suite] } }) });
  if (!response.ok) throw new Error(`Ollama HTTP ${response.status}: ${(await response.text()).slice(0, 200)}`);
  const data = await response.json() as { message?: Turn; error?: string };
  if (data.error || !data.message) throw new Error(`Ollama: ${data.error ?? "no message"}`);
  return data.message;
}

async function runCase(model: string, c: Case, signal: AbortSignal): Promise<Outcome> {
  const started = performance.now(), messages: Turn[] = c.messages.map((m: ChatMessage) => ({ role: m.role, content: m.content })), calls: Outcome["calls"] = [];
  try {
    // Up to three tool rounds, then the model must answer.
    for (let round = 0; round < 4; round++) {
      const reply = await chat(model, messages, c.suite, signal);
      const toolCalls = (c.suite === "tools" || c.suite === "followup") && round < 3 ? reply.tool_calls ?? [] : [];
      if (!toolCalls.length) return { text: reply.content ?? "", calls, elapsedMs: performance.now() - started };
      messages.push({ role: "assistant", content: reply.content ?? "", tool_calls: toolCalls });
      for (const call of toolCalls) {
        const moves = call.function.arguments?.moves;
        calls.push({ moves });
        const result = call.function.name === "analyse" ? analyseFromFeatures(c.features, moves) : { error: `Unknown tool ${call.function.name}` };
        messages.push({ role: "tool", tool_name: call.function.name, content: JSON.stringify(result) });
      }
    }
    return { text: "", calls, elapsedMs: performance.now() - started, error: "no answer after three tool rounds" };
  } catch (error) {
    signal.throwIfAborted();
    return { text: "", calls, elapsedMs: performance.now() - started, error: String(error) };
  }
}

if (import.meta.main) {
  const a = args({ model: { type: "string", default: "luna" }, dataset: { type: "string", default: "dataset" }, suites: { type: "string" }, quick: { type: "boolean", default: false },
    baseline: { type: "string" }, out: { type: "string" } });
  const model = String(a.model), suites = a.suites ? String(a.suites).split(",").map(s => s.trim()) as Suite[] : SUITES;
  const unknown = suites.filter(s => !SUITES.includes(s));
  if (unknown.length) throw new Error(`Unknown suites: ${unknown.join(", ")} (choose from ${SUITES.join(", ")})`);
  const installed = await installedOllama(undefined, model);
  if (!installed.available) throw new Error(`Ollama model "${model}" is not installed or Ollama is not running (for Luna: ollama create luna -f models/luna.Modelfile)`);
  const rows = await jsonl<InsightExample>(resolve(String(a.dataset), "test.jsonl"));
  if (rows.some(r => r.split !== "test")) throw new Error("The benchmark runs on the held-out test split only");
  const cases = buildCases(rows, a.quick ? SIZES.quick : SIZES.full, suites), caseSet = caseSetHash(cases);
  const controller = new AbortController();
  process.once("SIGINT", () => controller.abort(new Error("Interrupted")));
  console.error(`${BENCH_VERSION} · ${model} · ${cases.length} cases (${suites.map(s => `${s} ${cases.filter(c => c.suite === s).length}`).join(", ")}) · case set ${caseSet}`);
  const results: Result[] = [];
  for (const [i, c] of cases.entries()) {
    const result = score(c, await runCase(model, c, controller.signal));
    results.push(result);
    console.error(`${String(i + 1).padStart(3)}/${cases.length} ${result.pass ? "✓" : "✗"} ${c.id}${result.pass ? "" : `  ${result.reasons.slice(0, 2).join("; ")}`}`);
  }
  const summary = summarize(results);
  const stamp = new Date().toISOString().replace(/[:.]/g, "-");
  const out = resolve(String(a.out ?? `dataset/bench/${model.replace(/[^\w.-]+/g, "_")}-${stamp}.json`));
  const report: Record<string, unknown> = { bench: BENCH_VERSION, model, digest: installed.digest, createdAt: new Date().toISOString(), caseSet, quick: !!a.quick, ...summary, resultsFile: out.replace(/\.json$/, ".results.jsonl") };
  if (a.baseline) {
    const baselinePath = resolve(String(a.baseline)), baseline = await Bun.file(baselinePath).json() as { caseSet: string; overall: number; suites: Record<string, { score: number }>; resultsFile: string };
    if (baseline.caseSet !== caseSet) throw new Error(`Baseline ran a different case set (${baseline.caseSet} vs ${caseSet}): rerun both with the same dataset, BENCH_VERSION and --quick setting`);
    report.comparison = { baseline: baselinePath, ...compare(summary, results, baseline, await jsonl<Result>(baseline.resultsFile)) };
  }
  await writeJsonl(String(report.resultsFile), results);
  await atomic(out, report);
  console.log(JSON.stringify({ ...report, out }, null, 2));
}
