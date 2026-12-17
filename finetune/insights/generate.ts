import Anthropic from "@anthropic-ai/sdk";
import { mkdir } from "node:fs/promises";
import { resolve } from "node:path";
import { loadConfig } from "../../server/config";
import type { ChatMessage } from "../../server/narrator/client";
import { Analyzer } from "../../server/engine/analyze";
import { Maia } from "../../server/engine/maia";
import { EnginePool } from "../../server/engine/pool";
import { UciProcess } from "../../server/engine/uci-process";
import { evidenceFor } from "../../server/http/handlers/evidence";
import { MAIA_RATINGS } from "../../shared/constants";
import { fenKey, formatGemma4, hash, splitFor } from "../core";
import { args, atomic, gitSha, integer, interrupts, jsonl, writeJsonl } from "../io";
import { checkInsight } from "./check";
import { FEATURES_VERSION, INSIGHTS_PROMPT_VERSION, renderInsightPrompt, toFeatures, type InsightFeatures } from "./features";
import { FUNDAMENTAL_THEMES, PHASES, parsePuzzleCsv, sampleByTheme, samplePuzzles, type PuzzlePosition } from "./puzzles";
import { TEACHER_MODEL, teach, type TeacherResult } from "./teacher";

/** USD per million tokens for the default teacher (input, output). */
const PRICE = { input: 2, output: 10 };

async function pool<T>(items: T[], concurrency: number, work: (item: T) => Promise<void>) {
  let next = 0;
  await Promise.all(Array.from({ length: Math.min(concurrency, items.length) }, async () => {
    while (next < items.length) await work(items[next++]!);
  }));
}
/**
 * Lichess ids are case-sensitive ("0UOzo" and "0UoZo" are different puzzles) but macOS
 * filesystems are not, so a case-folded collision gets its own hashed file name. A file is
 * only ever read back for the puzzle id it actually holds.
 */
export async function featureFile(out: string, id: string) {
  const primary = resolve(out, "features", `${id}.json`), file = Bun.file(primary);
  if (await file.exists() && (await file.json()).puzzleId !== id) return resolve(out, "features", `${id}.${hash(id).slice(0, 8)}.json`);
  return primary;
}
async function readFeature(out: string, id: string): Promise<InsightFeatures | undefined> {
  const file = Bun.file(await featureFile(out, id));
  if (!await file.exists()) return undefined;
  const f = await file.json() as InsightFeatures;
  return f.puzzleId === id ? f : undefined;
}
/** Spreads Maia ratings evenly but deterministically across puzzles. */
const ratingFor = (id: string, seed: string, ratings: number[]) => ratings[parseInt(hash(`${seed}:rating:${id}`).slice(0, 8), 16) % ratings.length]!;

export interface FeatureOptions { puzzles: string; out: string; perPhase: number; depth: number; multipv: number; plies: number; engines: number; seed: string; minPopularity: number; minPlays: number }
export async function features(o: FeatureOptions) {
  const config = loadConfig();
  if (!config.LC0_PATH || !config.MAIA_WEIGHTS_DIR) throw new Error("Set LC0_PATH and MAIA_WEIGHTS_DIR (run bun run doctor)");
  const csv = await Bun.file(o.puzzles).text(), { puzzles, skipped } = parsePuzzleCsv(csv);
  const chosen = samplePuzzles(puzzles, o);
  const plan = { featuresVersion: FEATURES_VERSION, ...o, out: undefined, puzzles: undefined, csvSha256: hash(csv), ids: chosen.map(p => p.puzzle.id), gitSha: await gitSha() };
  const fingerprint = hash(JSON.stringify({ ...plan, gitSha: undefined }));
  const planPath = resolve(o.out, "plan.json");
  if (await Bun.file(planPath).exists() && (await Bun.file(planPath).json()).fingerprint !== fingerprint) throw new Error("Resume mismatch: this output directory was planned with other options or another CSV");
  await mkdir(resolve(o.out, "features"), { recursive: true });
  await atomic(planPath, { fingerprint, ...plan });
  console.error(JSON.stringify({ parsed: puzzles.length, skipped, chosen: chosen.length }));

  await extract(o, config, ratings => chosen.map(position => ({ position, rating: ratingFor(position.puzzle.id, o.seed, ratings) })), "features-summary.json");
}

type ExtractOptions = Pick<FeatureOptions, "out" | "depth" | "multipv" | "plies" | "engines">;
/**
 * Stockfish evidence for every position, plus Maia's human moves when the coaching rating has a
 * Maia-1 net (1100-1900). Higher ratings get no human data rather than a mislabelled proxy.
 * Positions are grouped by rating because switching Maia nets restarts lc0. Resumable per puzzle.
 */
async function extract(o: ExtractOptions, config: ReturnType<typeof loadConfig>, plan: (maiaRatings: number[]) => { position: PuzzlePosition; rating: number }[], summaryName: string) {
  const lifecycle = interrupts();
  const engines = new EnginePool(Array.from({ length: o.engines }, () => new UciProcess(config.STOCKFISH_PATH, { threads: 1, hashMb: 64, timeoutMs: 120000 })));
  const analyzer = new Analyzer(engines, undefined, { depth: o.depth, multipv: o.multipv });
  const maia = new Maia({ LC0_PATH: config.LC0_PATH, MAIA_WEIGHTS_DIR: config.MAIA_WEIGHTS_DIR, ENGINE_TIMEOUT_MS: config.ENGINE_TIMEOUT_MS }, analyzer);
  const errors: { id: string; error: string }[] = [];
  let done = 0;
  try {
    await engines.start(); await maia.start();
    if (!maia.health.available) throw new Error(`Maia unavailable: ${maia.health.error ?? "unknown"}`);
    const maiaRatings = maia.health.ratings.filter(r => (MAIA_RATINGS as readonly number[]).includes(r));
    const items = plan(maiaRatings);
    const groups = new Map<number, PuzzlePosition[]>();
    for (const { position, rating } of items) groups.set(rating, [...groups.get(rating) ?? [], position]);
    for (const [rating, group] of [...groups].sort((a, b) => a[0] - b[0])) await pool(group, o.engines, async position => {
      lifecycle.signal.throwIfAborted();
      const path = await featureFile(o.out, position.puzzle.id);
      if (await Bun.file(path).exists()) { done++; return; }
      try {
        const packet = await evidenceFor({ fen: position.fen, lastMove: position.lastMove, depth: o.depth, multipv: o.multipv }, analyzer, lifecycle.signal);
        const human = maiaRatings.includes(rating) ? await maia.humanMoves(position.fen, rating, lifecycle.signal, { depth: o.depth, multipv: o.multipv }) : null;
        await atomic(path, toFeatures(position, packet, human, o.plies, rating));
      } catch (error) {
        lifecycle.signal.throwIfAborted();
        errors.push({ id: position.puzzle.id, error: String(error) });
      }
      if (++done % 25 === 0) console.error(JSON.stringify({ done, of: items.length, rating, errors: errors.length }));
    });
    const rows: InsightFeatures[] = [];
    for (const { position } of items) { const f = await readFeature(o.out, position.puzzle.id); if (f) rows.push(f); }
    const summary = { features: rows.length, errors, engine: engines.name, maia: maia.engineName,
      phases: Object.fromEntries(PHASES.map(p => [p, rows.filter(r => r.phase === p).length])),
      ratings: Object.fromEntries([...new Set(items.map(i => i.rating))].sort().map(r => [r, rows.filter(x => x.rating === r).length])),
      withHumanData: rows.filter(r => r.human).length,
      bestMatchesPuzzle: rows.filter(r => r.lines[0]!.uci === r.solution[0]).length };
    await atomic(resolve(o.out, summaryName), summary);
    console.log(JSON.stringify({ ...summary, errors: errors.length }, null, 2));
  } finally {
    await maia.close(); await engines.kill(); lifecycle.close();
  }
}

/** Coaching ratings for the themed extension: the upper Maia nets, then 2000-2400 with no human data. */
export const THEME_RATINGS = [1700, 1900, 2000, 2100, 2200, 2300, 2400] as const;
export interface ThemeFeatureOptions extends ExtractOptions { puzzles: string; perTheme: number; seed: string; minPopularity: number; minPlays: number }
export async function themeFeatures(o: ThemeFeatureOptions) {
  const config = loadConfig();
  if (!config.LC0_PATH || !config.MAIA_WEIGHTS_DIR) throw new Error("Set LC0_PATH and MAIA_WEIGHTS_DIR (run bun run doctor)");
  const csv = await Bun.file(o.puzzles).text(), { puzzles } = parsePuzzleCsv(csv);
  const exclude = new Set<string>();
  const base = Bun.file(resolve(o.out, "plan.json"));
  if (await base.exists()) for (const id of (await base.json()).ids as string[]) exclude.add(id);
  const { chosen, counts, short } = sampleByTheme(puzzles, { themes: FUNDAMENTAL_THEMES, perTheme: o.perTheme, seed: o.seed, minPopularity: o.minPopularity, minPlays: o.minPlays, exclude });
  const ratingOf = (id: string) => THEME_RATINGS[parseInt(hash(`${o.seed}:theme-rating:${id}`).slice(0, 8), 16) % THEME_RATINGS.length]!;
  const plan = { featuresVersion: FEATURES_VERSION, kind: "themes", ...o, out: undefined, puzzles: undefined, csvSha256: hash(csv), ratings: THEME_RATINGS,
    themes: FUNDAMENTAL_THEMES, counts, short, ids: chosen.map(p => p.puzzle.id), ratingById: Object.fromEntries(chosen.map(p => [p.puzzle.id, ratingOf(p.puzzle.id)])) };
  const fingerprint = hash(JSON.stringify(plan)), planPath = resolve(o.out, "plan-themes.json");
  if (await Bun.file(planPath).exists() && (await Bun.file(planPath).json()).fingerprint !== fingerprint) throw new Error("Resume mismatch: plan-themes.json was made with other options or another CSV");
  await mkdir(resolve(o.out, "features"), { recursive: true });
  await atomic(planPath, { fingerprint, ...plan, gitSha: await gitSha() });
  console.error(JSON.stringify({ chosen: chosen.length, short }));
  await extract(o, config, () => chosen.map(position => ({ position, rating: plan.ratingById[position.puzzle.id]! })), "features-themes-summary.json");
}

export interface TeachOptions { out: string; limit?: number; concurrency: number; attempts: number; effort: "low" | "medium" | "high"; model: string; seed: string }
export async function teachAll(o: TeachOptions) {
  const rows = await loadFeatures(o.out);
  const todo = rows.slice(0, o.limit ?? rows.length);
  await mkdir(resolve(o.out, "drafts"), { recursive: true });
  const client = new Anthropic(), lifecycle = interrupts();
  let done = 0, spent = 0;
  try {
    await pool(todo, o.concurrency, async f => {
      lifecycle.signal.throwIfAborted();
      const path = resolve(o.out, "drafts", `${f.puzzleId}.json`);
      if (await Bun.file(path).exists()) return;
      let result: TeacherResult;
      try { result = await teach(client, renderInsightPrompt(f), f, o, lifecycle.signal); }
      catch (error) {
        lifecycle.signal.throwIfAborted();
        if (error instanceof Anthropic.AuthenticationError || error instanceof Anthropic.PermissionDeniedError) throw error;
        console.error(JSON.stringify({ id: f.puzzleId, error: String(error) })); return;
      }
      await atomic(path, { model: o.model, effort: o.effort, ...result });
      spent += result.drafts.reduce((s, d) => s + (d.usage.input * PRICE.input + d.usage.output * PRICE.output) / 1e6, 0);
      if (++done % 25 === 0) console.error(JSON.stringify({ done, of: todo.length, usd: Math.round(spent * 100) / 100 }));
    });
  } finally { lifecycle.close(); }
  const results = new Map<string, Result>();
  for (const f of rows) {
    const file = Bun.file(resolve(o.out, "drafts", `${f.puzzleId}.json`));
    if (!await file.exists()) continue;
    const saved = await file.json() as TeacherResult;
    results.set(f.puzzleId, { model: saved.accepted?.servedBy ?? o.model, drafts: saved.drafts.map(d => ({ text: d.text, stop: d.stop, usd: (d.usage.input * PRICE.input + d.usage.output * PRICE.output) / 1e6 })) });
  }
  return assemble(o.out, o.seed, rows, results, { model: o.model, via: "anthropic-api", effort: o.effort, attempts: o.attempts });
}

/** Features from features.jsonl, or from per-puzzle checkpoints when a run stopped early. */
export async function loadFeatures(out: string): Promise<InsightFeatures[]> {
  const ids: string[] = [];
  for (const name of ["plan.json", "plan-themes.json"]) { const file = Bun.file(resolve(out, name)); if (await file.exists()) ids.push(...(await file.json()).ids as string[]); }
  if (!ids.length) return jsonl<InsightFeatures>(resolve(out, "features.jsonl"));
  const rows: InsightFeatures[] = [];
  for (const id of new Set(ids)) { const f = await readFeature(out, id); if (f) rows.push(f); }
  return rows;
}

// ---- Local teacher: a Claude Code Sonnet subagent writes drafts into teacher/ ----
const batchName = (i: number) => `batch-${String(i).padStart(3, "0")}`;
const LOCAL_TEACHER = `# Insights teacher instructions

You are the teacher for Luna's Insights dataset. For one batch:

1. Read \`teacher/SYSTEM.md\` (the coach instructions) and \`teacher/<batch>.prompts.jsonl\`.
   Each line is {"puzzleId", "prompt"}. Read only these two files: do not open features/,
   puzzles/ or anything else, so you know exactly what the student will know.
2. For every line, write the insight the system instructions ask for, using only that prompt.
   Some prompts (ratings above 1900) have no "What players ... choose here" line: there is no
   human-move data, so say nothing about what players choose, how popular a move is, or whether
   it is hard to find. Coach the idea, the line and the lesson for a strong player instead.
3. Write \`teacher/<batch>.drafts.jsonl\`: one line per puzzle, {"puzzleId": "...", "text": "..."}.
4. Run \`bun finetune/insights/generate.ts check --out dataset --batch <batch>\`. It prints each
   rejected puzzle with the checker's reasons. Rewrite only those texts in the drafts file
   (replace the line) and run check again. Stop after 3 rounds; leave hopeless ones as they are.
5. Report the final "accepted N/M" line.
`;

export async function writePrompts(out: string, batchSize: number) {
  const rows = await loadFeatures(out), dir = resolve(out, "teacher");
  await mkdir(dir, { recursive: true });
  const [system] = renderInsightPrompt(rows[0]!);
  await Bun.write(resolve(dir, "SYSTEM.md"), system!.content + "\n");
  await Bun.write(resolve(dir, "README.md"), LOCAL_TEACHER);
  // Append-only: existing batches (and their drafts) are never rewritten; new puzzles get new batches.
  const existing = (await Array.fromAsync(new Bun.Glob("batch-*.prompts.jsonl").scan(dir))).sort();
  const covered = new Set<string>();
  for (const name of existing) for (const r of await jsonl<{ puzzleId: string }>(resolve(dir, name))) covered.add(r.puzzleId);
  const fresh = rows.filter(f => !covered.has(f.puzzleId)), batches: string[] = [];
  for (let i = 0; i * batchSize < fresh.length; i++) {
    const name = batchName(existing.length + i + 1);
    await writeJsonl(resolve(dir, `${name}.prompts.jsonl`), fresh.slice(i * batchSize, (i + 1) * batchSize).map(f => ({ puzzleId: f.puzzleId, prompt: renderInsightPrompt(f)[1]!.content })));
    batches.push(name);
  }
  console.log(JSON.stringify({ features: rows.length, alreadyBatched: covered.size, newBatches: batches, batchSize, dir }, null, 2));
}

async function readDrafts(path: string) {
  if (!await Bun.file(path).exists()) return [];
  return jsonl<{ puzzleId: string; text: string }>(path);
}
export async function checkBatch(out: string, batch: string) {
  const byId = new Map((await loadFeatures(out)).map(f => [f.puzzleId, f]));
  const prompts = await jsonl<{ puzzleId: string }>(resolve(out, "teacher", `${batch}.prompts.jsonl`));
  const drafts = new Map((await readDrafts(resolve(out, "teacher", `${batch}.drafts.jsonl`))).map(d => [d.puzzleId, d.text]));
  const report = prompts.map(({ puzzleId }) => {
    const text = drafts.get(puzzleId), f = byId.get(puzzleId);
    if (!f) return { puzzleId, ok: false, reasons: ["unknown puzzle"] };
    if (text === undefined) return { puzzleId, ok: false, reasons: ["no draft yet"] };
    return { puzzleId, ...checkInsight(text, f) };
  });
  for (const r of report.filter(r => !r.ok)) console.log(`${r.puzzleId}: ${r.reasons.join("; ")}`);
  const history = resolve(out, "teacher", `${batch}.check.json`);
  const rounds = await Bun.file(history).exists() ? (await Bun.file(history).json()).rounds as number[] : [];
  const accepted = report.filter(r => r.ok).length;
  await atomic(history, { batch, rounds: [...rounds, accepted], total: report.length, rejected: report.filter(r => !r.ok) });
  console.log(`accepted ${accepted}/${report.length}`);
}

/** The last draft line per puzzle is final; the checker decides again here whether it becomes a row. */
export async function assembleLocal(out: string, seed: string, model: string) {
  const rows = await loadFeatures(out), dir = resolve(out, "teacher"), results = new Map<string, Result>();
  for (const name of (await Array.fromAsync(new Bun.Glob("batch-*.drafts.jsonl").scan(dir))).sort())
    for (const d of await readDrafts(resolve(dir, name))) results.set(d.puzzleId, { model, drafts: [{ text: d.text, stop: "end_turn", usd: 0 }] });
  return assemble(out, seed, rows, results, { model, via: "claude-code-subagent", effort: null, attempts: 3 });
}

export interface InsightExample { id: string; split: "train" | "val" | "test"; family: string; fen: string; puzzleId: string; phase: string; rating: number; themes: string[]; chatFormat: "gemma4"; targetSource: "teacher"; teacherModel: string; attempts: number; messages: ChatMessage[]; features: InsightFeatures }
interface Result { model: string; drafts: { text: string; stop: string | null; usd: number }[] }
/** The checker is re-run here: it is the only authority on which drafts become training rows. */
async function assemble(out: string, seed: string, rows: InsightFeatures[], results: Map<string, Result>, teacher: { model: string; via: string; effort: string | null; attempts: number }) {
  const examples: InsightExample[] = [], rejected: { puzzleId: string; drafts: { text: string; reasons: string[] }[] }[] = [];
  const counts = { features: rows.length, drafted: 0, accepted: 0, rejected: 0, refusals: 0, retried: 0, usd: 0 };
  for (const f of rows) {
    const saved = results.get(f.puzzleId);
    if (!saved?.drafts.length) continue;
    counts.drafted++;
    counts.usd += saved.drafts.reduce((s, d) => s + d.usd, 0);
    if (saved.drafts.some(d => d.stop === "refusal")) counts.refusals++;
    if (saved.drafts.length > 1) counts.retried++;
    const checked = saved.drafts.map(d => ({ ...d, check: d.stop === "end_turn" ? checkInsight(d.text, f) : { ok: false, reasons: [`stop_reason ${d.stop}`], words: 0 } }));
    const accepted = checked.find(d => d.check.ok);
    if (!accepted) { counts.rejected++; rejected.push({ puzzleId: f.puzzleId, drafts: checked.map(d => ({ text: d.text, reasons: d.check.reasons })) }); continue; }
    counts.accepted++;
    const messages = [...renderInsightPrompt(f), { role: "assistant" as const, content: accepted.text.trim() }];
    examples.push({ id: hash(JSON.stringify([f.puzzleId, messages])).slice(0, 24), split: splitFor(f.fen, seed), family: fenKey(f.fen), fen: f.fen,
      puzzleId: f.puzzleId, phase: f.phase, rating: f.rating, themes: f.themes, chatFormat: "gemma4", targetSource: "teacher", teacherModel: saved.model,
      attempts: saved.drafts.length, messages, features: f });
  }
  counts.usd = Math.round(counts.usd * 100) / 100;
  if (!examples.length) throw new Error("No accepted insights yet; inspect the drafts and rejected.jsonl");
  for (const split of ["train", "val", "test"] as const) await writeJsonl(resolve(out, `${split}.jsonl`), examples.filter(e => e.split === split));
  await writeJsonl(resolve(out, "rejected.jsonl"), rejected);
  const prompt = examples[0]!.messages.slice(0, -1);
  await atomic(resolve(out, "template-parity.json"), { messages: prompt, generationPrompt: formatGemma4(prompt), trainingText: formatGemma4(examples[0]!.messages, false) });
  const plan = await Bun.file(resolve(out, "plan.json")).json();
  const themed = Bun.file(resolve(out, "plan-themes.json")), themePlan = await themed.exists() ? await themed.json() : null;
  const themeCoverage = Object.fromEntries(FUNDAMENTAL_THEMES.map(t => [t, examples.filter(e => e.themes.includes(t)).length]));
  const manifest = { schema: "luna.insights.v1", promptVersion: INSIGHTS_PROMPT_VERSION, featuresVersion: FEATURES_VERSION, targetModel: "google/gemma-4-E4B-it", chatFormat: "gemma4",
    fingerprint: hash(JSON.stringify([plan.fingerprint, themePlan?.fingerprint ?? null, teacher, examples.map(e => e.id)])), features: plan, themeFeatures: themePlan, teacher, counts,
    ratings: Object.fromEntries([...new Set(examples.map(e => e.rating))].sort().map(r => [r, examples.filter(e => e.rating === r).length])),
    withHumanData: examples.filter(e => e.features.human).length, themeCoverage,
    examples: examples.length, splits: Object.fromEntries(["train", "val", "test"].map(s => [s, examples.filter(e => e.split === s).length])),
    phases: Object.fromEntries(PHASES.map(p => [p, examples.filter(e => e.phase === p).length])),
    note: "Teacher drafts pass finetune/insights/check.ts; prompts carry no puzzle themes or solutions. Upload this folder as a private Kaggle Dataset." };
  await atomic(resolve(out, "manifest.json"), manifest);
  console.log(JSON.stringify(manifest, null, 2));
  return manifest;
}

if (import.meta.main) {
  const [command] = process.argv.slice(2);
  process.argv.splice(2, 1);
  const a = args({ puzzles: { type: "string" }, out: { type: "string" }, "per-phase": { type: "string" }, depth: { type: "string" }, multipv: { type: "string" }, plies: { type: "string" }, engines: { type: "string" },
    seed: { type: "string" }, "min-popularity": { type: "string" }, "min-plays": { type: "string" }, limit: { type: "string" }, concurrency: { type: "string" }, attempts: { type: "string" },
    effort: { type: "string" }, model: { type: "string" }, n: { type: "string" }, "per-theme": { type: "string" }, "batch-size": { type: "string" }, batch: { type: "string" } });
  const out = resolve(String(a.out ?? "dataset")), seed = String(a.seed ?? "luna-insights-v1");
  if (command === "features") {
    if (!a.puzzles) throw new Error("Required: --puzzles <lichess_db_puzzle.csv>");
    await features({ puzzles: resolve(String(a.puzzles)), out, seed, perPhase: integer(a["per-phase"], 700, 1, 100000), depth: integer(a.depth, loadConfig().DEFAULT_DEPTH, 1, 30),
      multipv: integer(a.multipv, 3, 1, 5), plies: integer(a.plies, 8, 1, 12), engines: integer(a.engines, 4, 1, 16), minPopularity: integer(a["min-popularity"], 80, 0, 100), minPlays: integer(a["min-plays"], 200, 0, 1e9) });
  } else if (command === "themes") {
    if (!a.puzzles) throw new Error("Required: --puzzles <lichess_db_puzzle.csv>");
    await themeFeatures({ puzzles: resolve(String(a.puzzles)), out, seed, perTheme: integer(a["per-theme"], 30, 1, 10000), depth: integer(a.depth, loadConfig().DEFAULT_DEPTH, 1, 30),
      multipv: integer(a.multipv, 3, 1, 5), plies: integer(a.plies, 8, 1, 12), engines: integer(a.engines, 2, 1, 16), minPopularity: integer(a["min-popularity"], 80, 0, 100), minPlays: integer(a["min-plays"], 200, 0, 1e9) });
  } else if (command === "preview") {
    for (const f of (await loadFeatures(out)).slice(0, integer(a.n, 3, 1, 50)))
      console.log(renderInsightPrompt(f).map(m => `[${m.role}]\n${m.content}`).join("\n\n") + "\n" + "-".repeat(60));
  } else if (command === "teach") {
    const effort = String(a.effort ?? "medium");
    if (!["low", "medium", "high"].includes(effort)) throw new Error("--effort must be low, medium or high");
    await teachAll({ out, seed, ...(a.limit ? { limit: integer(a.limit, 1) } : {}), concurrency: integer(a.concurrency, 4, 1, 32), attempts: integer(a.attempts, 3, 1, 5), effort: effort as TeachOptions["effort"], model: String(a.model ?? TEACHER_MODEL) });
  } else if (command === "prompts") {
    await writePrompts(out, integer(a["batch-size"], 50, 1, 1000));
  } else if (command === "check") {
    if (!a.batch || !/^batch-\d{3}$/.test(String(a.batch))) throw new Error("Required: --batch batch-NNN");
    await checkBatch(out, String(a.batch));
  } else if (command === "assemble") {
    await assembleLocal(out, seed, String(a.model ?? TEACHER_MODEL));
  } else throw new Error("Usage: bun finetune/insights/generate.ts <features|themes|preview|prompts|check|assemble|teach> [--out dataset] [...]");
}
