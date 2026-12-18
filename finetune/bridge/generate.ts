#!/usr/bin/env bun
/**
 * Builds the four-stage domain-adaptation curriculum for the Leela -> decoder bridge
 * (arXiv:2610.03695v1, section 3.2, tables 7 and 8) from the local Lichess puzzle CSV.
 *
 *   bun finetune/bridge/generate.ts [--out dataset/bridge] [--seed 7] [--scale 1]
 *
 * Positions are the puzzle start and every position along its solution. Splits go by puzzle id,
 * and puzzles in the Insights val/test splits never reach bridge training. Each stage's train file
 * already holds the paper's replay mixture; val and test files are that stage's own questions only,
 * balanced by task. Every row is self-checked: its answer must round-trip through the scorer's parser.
 */
import { mkdir } from "node:fs/promises";
import { join, resolve } from "node:path";
import { parseArgs } from "node:util";
import { hash } from "../core";
import { parsePuzzleCsv } from "../insights/puzzles";
import { Position } from "../../server/chess/position";
import { makeRow, pick, rng, selfCheck, SPECIAL_TOKENS, STAGES, STAGE_TASKS, type QaRow, type Rng, type Stage, type Task } from "./qa";

const ROOT = resolve(import.meta.dir, "../..");
const { values } = parseArgs({ args: Bun.argv.slice(2), options: {
  out: { type: "string", default: "dataset/bridge" },
  puzzles: { type: "string", default: "dataset/puzzles/lichess_db_puzzle.partial.csv" },
  seed: { type: "string", default: "7" },
  scale: { type: "string", default: "1" },
} });
const scale = Number(values.scale);

/** Train rows per stage (scaled), and the paper's table 8 replay mixture. */
const TRAIN_ROWS: Record<Stage, number> = { "static-current": 60_000, "dynamic-current": 80_000, "static-future": 40_000, "dynamic-future": 80_000 };
const MIXTURE: Record<Stage, [Stage, number][]> = {
  "static-current": [["static-current", 1]],
  "dynamic-current": [["static-current", 0.1], ["dynamic-current", 0.9]],
  "static-future": [["static-current", 0.06], ["dynamic-current", 0.08], ["static-future", 0.86]],
  "dynamic-future": [["static-current", 0.06], ["dynamic-current", 0.06], ["static-future", 0.08], ["dynamic-future", 0.8]],
};
const EVAL_PER_TASK = { val: 40, test: 50 };

interface Pos { fen: string; puzzleId: string; line: string[]; check: boolean; mate: boolean }
type Split = "train" | "val" | "test";

function splitOf(puzzleId: string): Split {
  const b = parseInt(hash(`bridge:${puzzleId}`).slice(0, 8), 16) % 100;
  return b < 2 ? "test" : b < 4 ? "val" : "train";
}

async function insightsHeldOut(): Promise<Set<string>> {
  const ids = new Set<string>();
  for (const split of ["val", "test"]) {
    const file = Bun.file(join(ROOT, "dataset", `${split}.jsonl`));
    if (!(await file.exists())) continue;
    for (const line of (await file.text()).split("\n")) if (line) ids.add(JSON.parse(line).puzzleId);
  }
  return ids;
}

/** Every position of a puzzle: the start (after the setup move) and after each solution move, with the SAN line that follows. */
function positionsOf(puzzleId: string, fenBefore: string, uci: string[]): Pos[] {
  try {
    let p = Position.fromStrictFen(fenBefore).play(uci[0]!);
    const fens: string[] = [p.fen()], sans: string[] = [];
    for (const u of uci.slice(1)) {
      sans.push(p.legalMoves().find(m => m.uci === u)!.san);
      p = p.play(u);
      fens.push(p.fen());
    }
    return fens.map((fen, i) => {
      const s = Position.fromFen(fen).status();
      return { fen, puzzleId, line: sans.slice(i), check: s.check, mate: s.checkmate };
    });
  } catch { return []; }
}

/** 1 to 8 moves from `pos`: the puzzle's own line when long enough, otherwise random legal moves. */
function futureMoves(pos: Pos, r: Rng): string[] | undefined {
  const n = 1 + Math.floor(r() * 8);
  const own = r() < 0.5 ? pos.line.slice(0, n) : [];
  let p = Position.fromFen(pos.fen);
  for (const san of own) p = p.play(p.legalMoves().find(m => m.san === san)!.uci);
  const moves = [...own];
  while (moves.length < n) {
    const legal = p.legalMoves();
    if (!legal.length) break;
    const m = pick(r, legal);
    moves.push(m.san);
    p = p.play(m.uci);
  }
  return moves.length ? moves : undefined;
}

function choosePosition(pool: Pos[], inCheck: Pos[], task: Task, r: Rng): Pos {
  if ((task === "check_escapes" || task === "checkmate") && inCheck.length && r() < 0.7) return pick(r, inCheck);
  return pick(r, pool);
}

function buildRows(stage: Stage, count: number, pool: Pos[], inCheck: Pos[], r: Rng, split: Split, perTask = false): QaRow[] {
  const rows: QaRow[] = [];
  const tasks = STAGE_TASKS[stage];
  const future = stage.endsWith("future");
  let attempts = 0;
  for (let i = 0; rows.length < count && attempts < count * 20; i++, attempts++) {
    const task = perTask ? tasks[rows.length % tasks.length]! : pick(r, tasks);
    // Future questions about checks need the check to happen after the moves, so pick from the whole pool.
    const pos = future ? pick(r, pool) : choosePosition(pool, inCheck, task, r);
    const moves = future ? futureMoves(pos, r) : [];
    if (!moves) continue;
    const row = makeRow(stage, task, pos.fen, moves, r, pos.puzzleId, hash(`${split}:${stage}:${pos.fen}:${moves.join(" ")}:${task}:${i}`).slice(0, 16));
    if (!row) continue;
    if (!selfCheck(row)) throw new Error(`self-check failed: ${JSON.stringify(row)}`);
    rows.push(row);
  }
  return rows;
}

async function writeJsonl(path: string, rows: QaRow[]) { await Bun.write(path, rows.map(r => JSON.stringify(r)).join("\n") + "\n"); }

async function main() {
  const seed = Number(values.seed);
  const out = resolve(ROOT, values.out!);
  await mkdir(out, { recursive: true });
  const { puzzles, skipped } = parsePuzzleCsv(await Bun.file(resolve(ROOT, values.puzzles!)).text());
  const heldOut = await insightsHeldOut();
  const pools: Record<Split, Pos[]> = { train: [], val: [], test: [] };
  let excluded = 0;
  for (const p of puzzles) {
    const split = splitOf(p.id);
    if (split === "train" && heldOut.has(p.id)) { excluded++; continue; }
    pools[split].push(...positionsOf(p.id, p.fenBefore, p.moves));
  }
  const checks = Object.fromEntries((Object.keys(pools) as Split[]).map(s => [s, pools[s].filter(p => p.check)])) as Record<Split, Pos[]>;
  console.log(`puzzles ${puzzles.length} (skipped ${skipped}, excluded ${excluded} held out by Insights); positions ${JSON.stringify(Object.fromEntries(Object.entries(pools).map(([k, v]) => [k, v.length])))}`);

  const counts: Record<string, Record<string, number>> = {};
  for (const [si, stage] of STAGES.entries()) {
    const r = rng(seed * 1000 + si);
    const n = Math.round(TRAIN_ROWS[stage] * scale);
    const train: QaRow[] = [];
    for (const [source, share] of MIXTURE[stage]) train.push(...buildRows(source, Math.round(n * share), pools.train, checks.train, r, "train"));
    // Shuffle so replayed rows are spread through the stage.
    for (let i = train.length - 1; i > 0; i--) { const j = Math.floor(r() * (i + 1)); [train[i], train[j]] = [train[j]!, train[i]!]; }
    const tasks = STAGE_TASKS[stage].length;
    const val = buildRows(stage, EVAL_PER_TASK.val * tasks, pools.val, checks.val, r, "val", true);
    const test = buildRows(stage, EVAL_PER_TASK.test * tasks, pools.test, checks.test, r, "test", true);
    const name = `stage${si + 1}`;
    await writeJsonl(join(out, `${name}-train.jsonl`), train);
    await writeJsonl(join(out, `${name}-val.jsonl`), val);
    await writeJsonl(join(out, `${name}-test.jsonl`), test);
    counts[name] = { train: train.length, val: val.length, test: test.length };
    console.log(`${name} ${stage}: ${JSON.stringify(counts[name])}`);
  }
  await Bun.write(join(out, "manifest.json"), JSON.stringify({
    schema: "luna.bridge.v1", paper: "arXiv:2610.03695v1", seed, scale, createdAt: new Date().toISOString(),
    stages: STAGES.map((stage, i) => ({ name: `stage${i + 1}`, stage, mixture: MIXTURE[stage], tasks: STAGE_TASKS[stage] })),
    counts, specialTokens: SPECIAL_TOKENS,
    source: "Lichess puzzle database (CC0), split by puzzle id; Insights val/test puzzles excluded from train",
  }, null, 2) + "\n");
}

if (import.meta.main) await main();
