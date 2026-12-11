import { expect, test } from "bun:test";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { evidencePacketSchema } from "../../shared/schemas";
import type { ExplainRequest } from "../../shared/types";
import { claimPhrasings, factsFor, fenKey, formatLfm2, makeExample, score, splitFor, targets } from "../../finetune/core";
import { benchmarks, choosePositions, fromOpenings } from "../../finetune/sources";
import { atomic, jsonl, writeJsonl } from "../../finetune/io";
import { scoreGenerations, summarizeScores } from "../../finetune/evaluate";
import { draftMessages, prefix, renderBrief, wrapperBrief } from "../../server/narrator/prompts";
import { Narrator } from "../../server/narrator/explain";
import type { ModelRuntime } from "../../server/narrator/client";
const packets = await Promise.all(["01-start", "02-absolute-pin", "05-fork", "09-pawn-structure"].map(async id => evidencePacketSchema.parse(await Bun.file(new URL(`../fixtures/evidence/${id}.json`, import.meta.url)).json())));
const request = (i: number, level: ExplainRequest["level"] = "intermediate"): ExplainRequest => ({ fen: packets[i]!.position.fen, ...(packets[i]!.playedMove ? { move: packets[i]!.playedMove!.move.uci } : {}), type: packets[i]!.playedMove ? "why_mistake" : "why_best", level });

test("targets are deterministic, bounded, and every emitted wording passes the actual gates", () => {
  let count = 0, rejected = 0;
  for (const [i, p] of packets.entries()) for (const level of ["beginner", "intermediate", "advanced"] as const) for (const kind of ["narrative", "wrapper"] as const) {
    const r = request(i, level), proposed = targets(p, r, kind);
    expect(targets(p, r, kind)).toEqual(proposed); rejected += proposed.rejected;
    for (const target of proposed.accepted) {
      expect(score(target, p, r, kind).accepted).toBe(true);
      const a = makeExample(p, r, "fixture", "seed", target, kind);
      expect(makeExample(p, r, "fixture", "seed", target, kind)).toEqual(a); count++;
    }
    for (const claim of factsFor(p, r).claims) expect(claimPhrasings(claim).length).toBeGreaterThanOrEqual(3);
  }
  expect(count).toBeGreaterThan(30); expect(rejected).toBeGreaterThan(0);
}, 30000);
test("same FEN across clocks and all target variants share a split; benchmark FENs are reserved", () => {
  const p = packets[0]!, key = fenKey(p.position.fen);
  const clocks = p.position.fen.split(" ").slice(0, 4).join(" ") + " 19 25";
  expect(fenKey(clocks)).toBe(key); expect(splitFor(clocks, "seed")).toBe(splitFor(p.position.fen, "seed"));
  const source = fromOpenings("eco\tname\tpgn\nA00\tOne\t1. e4 e5\nB00\tTransposition\t1. e4 c5\n");
  const selected = choosePositions(source, benchmarks, "seed", 1000);
  expect(new Set(selected.map(s => fenKey(s.fen))).size).toBe(selected.length);
  expect(selected.some(s => benchmarks.some(b => fenKey(s.fen) === fenKey(b.fen)))).toBe(false);
  expect(choosePositions(source, benchmarks, "seed", 1000)).toEqual(selected);
  const splits = new Map<string, string>();
  for (const item of selected) for (const fen of [item.fen, item.fen.split(" ").slice(0, 4).join(" ") + " 0 80"]) {
    const k = fenKey(fen), split = splitFor(fen, "seed");
    if (splits.has(k)) expect(splits.get(k)).toBe(split); splits.set(k, split);
  }
});
test("training messages match runtime system, few-shots, wrapper and evidence brief byte for byte", () => {
  const p = packets[1]!, r = request(1), { context, claims } = factsFor(p, r);
  expect(draftMessages(p, claims, r, context)).toEqual([...prefix(r.level), { role: "user", content: renderBrief(p, claims, r.level, r, context) }]);
  expect(draftMessages(p, claims, r, context, true).at(-1)!.content).toBe(wrapperBrief);
  const prompt = [{ role: "system" as const, content: "Coach." }, { role: "user" as const, content: "Why?" }];
  expect(formatLfm2(prompt)).toBe("<|startoftext|><|im_start|>system\nCoach.<|im_end|>\n<|im_start|>user\nWhy?<|im_end|>\n<|im_start|>assistant\n");
  expect(formatLfm2([...prompt, { role: "assistant", content: "Answer." }], false)).toEndWith("assistant\nAnswer.<|im_end|>\n");
});
test("extracted gates agree with the production pipeline for valid and invalid drafts", async () => {
  const p = packets[1]!, r = request(1), valid = targets(p, r).accepted[0]!;
  for (const text of [valid, valid + " The queen wins a dragon.", "", "You have a tactical advantage."]) {
    const runtime: ModelRuntime = { state: "ready", modelHash: "fixture", loadMs: 0, peakMemoryBytes: null, async ensureReady() {}, async stop() {}, async *generate() { yield text; } };
    const narrator = new Narrator({ NARRATOR_MODE: "model", NARRATOR_MAX_TOKENS: 360, NARRATOR_TEMPERATURE: .3 }, runtime, () => factsFor(p, r).context);
    let mode = "";
    for await (const event of narrator.explain(p, r, new AbortController().signal)) if (event.event === "done") mode = event.data.mode;
    expect(mode === "model").toBe(score(text, p, r).accepted);
  }
});
test("offline scorer counts missing/error/hallucinated generations as rejects and refuses duplicate IDs", () => {
  const p = packets[1]!, r = request(1), target = targets(p, r).accepted[0]!, row = makeExample(p, r, "fixture", "seed", target);
  const accepted = scoreGenerations([row], [{ id: row.id, text: target, elapsedMs: 25 }]);
  expect(summarizeScores(accepted).acceptRate).toBe(1); expect(summarizeScores(accepted).latencyMs.p50).toBe(25);
  expect(scoreGenerations([row], [])[0]!.reasons).toEqual(["Missing generation"]);
  expect(scoreGenerations([row], [{ id: row.id, text: target, elapsedMs: 5, error: "Timeout" }])[0]!.accepted).toBe(false);
  expect(scoreGenerations([row], [{ id: row.id, text: "The queen wins a dragon.", elapsedMs: 1 }])[0]!.accepted).toBe(false);
  const gen = { id: row.id, text: target, elapsedMs: 1 };
  expect(() => scoreGenerations([row], [gen, gen])).toThrow("duplicate");
  expect(() => scoreGenerations([row], [{ ...gen, id: "wrong" }])).toThrow("Unknown");
});
test("checkpoint and JSONL helpers only write to a temporary directory", async () => {
  const dir = await mkdtemp(join(tmpdir(), "luna-finetune-unit-"));
  try { await atomic(join(dir, "checkpoint.json"), { done: true }); await writeJsonl(join(dir, "rows.jsonl"), [{ id: 1 }]); expect(await jsonl(join(dir, "rows.jsonl"))).toEqual([{ id: 1 }]); }
  finally { await rm(dir, { recursive: true, force: true }); }
});
test("Kaggle notebook code equals the Python recipe, compiles, and format oracle matches TypeScript", async () => {
  const source = await Bun.file(new URL("../../finetune/kaggle_lfm2_lora.py", import.meta.url)).text();
  const notebook = await Bun.file(new URL("../../finetune/kaggle_lfm2_lora.ipynb", import.meta.url)).json();
  const code = notebook.cells.filter((c: { cell_type: string }) => c.cell_type === "code").map((c: { source: string[] }) => c.source.join("")).join("\n");
  const scriptCode = source.split("# %%").filter(s => s.trim() && !s.startsWith(" [markdown]")).map(s => s.replace(/^\n+/, "")).join("\n");
  expect(code).toBe(scriptCode);
  const prompt = [{ role: "system" as const, content: "Coach. ♟" }, { role: "user" as const, content: "Why?\nRd2" }];
  const child = Bun.spawn(["python3", "-c", "import ast,json,sys; tree=ast.parse(sys.stdin.read()); node=next(n for n in tree.body if isinstance(n,ast.FunctionDef) and n.name=='format_lfm2'); ns={}; exec(compile(ast.Module(body=[node],type_ignores=[]),'formatter','exec'),ns); print(json.dumps(ns['format_lfm2'](json.loads(sys.argv[1]))))", JSON.stringify(prompt)], { stdin: "pipe", stdout: "pipe", stderr: "pipe" });
  child.stdin.write(source); child.stdin.end();
  const result = await new Response(child.stdout).text();
  expect(await child.exited).toBe(0); expect(JSON.parse(result)).toBe(formatLfm2(prompt));
  expect(source.indexOf('raise RuntimeError("Kaggle only')).toBeLessThan(source.indexOf('"pip", "install"'));
});
test("teacher is opt-in, requests thinking off, and rejects reasoning-bearing replies", async () => {
  const { teacherDraft } = await import("../../finetune/teacher");
  const original = globalThis.fetch; const bodies: Record<string, unknown>[] = [];
  let reasoning = true;
  globalThis.fetch = (async (url: string | URL | Request, init?: RequestInit) => {
    expect(String(url)).toBe("http://127.0.0.1:11434/api/chat");
    bodies.push(JSON.parse(String(init?.body)));
    return Response.json({ message: { content: "Focus on the verified ideas.", ...(reasoning ? { thinking: "present" } : {}) } });
  }) as typeof fetch;
  try {
    const t = { url: "http://127.0.0.1:11434", model: "fixture", ollama: true };
    await expect(teacherDraft(t, [{ role: "user", content: "Fixture" }], new AbortController().signal)).rejects.toThrow("thinking-off");
    reasoning = false;
    expect(await teacherDraft(t, [{ role: "user", content: "Fixture" }], new AbortController().signal)).toBe("Focus on the verified ideas.");
    expect(bodies[0]).toMatchObject({ think: false, stream: false, options: { num_predict: 640, temperature: .3 } });
  } finally { globalThis.fetch = original; }
});
test("held-out loader refuses actual cross-split transpositions", async () => {
  const { loadHeldOut } = await import("../../finetune/evaluate");
  const { PROMPT_VERSION } = await import("../../server/narrator/prompts");
  const dir = await mkdtemp(join(tmpdir(), "luna-finetune-leak-"));
  try {
    const p = packets[1]!, r = request(1), row = makeExample(p, r, "fixture", "seed", targets(p, r).accepted[0]!);
    await atomic(join(dir, "manifest.json"), { config: { promptVersion: PROMPT_VERSION } });
    for (const name of ["train", "val", "test", "benchmarks"]) await writeJsonl(join(dir, name + ".jsonl"), name === "val" || name === "benchmarks" ? [] : [row]);
    await expect(loadHeldOut(dir)).rejects.toThrow("FEN leakage");
  } finally { await rm(dir, { recursive: true, force: true }); }
});
