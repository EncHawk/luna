import { mkdir, rename } from "node:fs/promises";
import { dirname, resolve } from "node:path";
import { parseArgs } from "node:util";
import { Analyzer } from "../server/engine/analyze";
import { EnginePool } from "../server/engine/pool";
import { UciProcess } from "../server/engine/uci-process";
import type { AnalysisProgress, AnalyzeOptions } from "../shared/types";
export function args(options: Record<string, { type: "string" | "boolean"; default?: string | boolean }>) {
  return parseArgs({ args: process.argv.slice(2), options, strict: true }).values;
}
export function integer(value: unknown, fallback: number, min = 1, max = 100000) {
  const n = value === undefined ? fallback : Number(value);
  if (!Number.isSafeInteger(n) || n < min || n > max) throw new Error(`Expected integer ${min}..${max}: ${value}`);
  return n;
}
export async function atomic(path: string, value: unknown) {
  await mkdir(dirname(path), { recursive: true });
  await Bun.write(path + ".tmp", JSON.stringify(value, null, 2) + "\n");
  await rename(path + ".tmp", path);
}
export async function jsonl<T>(path: string): Promise<T[]> {
  const lines = (await Bun.file(path).text()).trim().split("\n").filter(Boolean);
  return lines.map((line, i) => { try { return JSON.parse(line) as T; } catch { throw new Error(`${path}:${i + 1}: invalid JSON`); } });
}
export async function writeJsonl(path: string, rows: unknown[]) {
  await mkdir(dirname(path), { recursive: true });
  await Bun.write(path + ".tmp", rows.map(row => JSON.stringify(row)).join("\n") + (rows.length ? "\n" : ""));
  await rename(path + ".tmp", path);
}
export async function gitSha() {
  const process = Bun.spawn(["git", "rev-parse", "HEAD"], { cwd: resolve(import.meta.dir, ".."), stdout: "pipe" });
  const sha = (await new Response(process.stdout).text()).trim();
  if (await process.exited) throw new Error("Cannot record dataset git SHA");
  return sha;
}
export function interrupts() {
  const controller = new AbortController();
  const stop = () => controller.abort(new Error("Interrupted"));
  process.once("SIGINT", stop); process.once("SIGTERM", stop);
  return { signal: controller.signal, close() { process.removeListener("SIGINT", stop); process.removeListener("SIGTERM", stop); } };
}
export function engine(stockfish: string, depth: number, multipv: number, movetime?: number) {
  const pool = new EnginePool([new UciProcess(stockfish, { threads: 1, hashMb: 64, timeoutMs: 120000 })]);
  class BudgetAnalyzer extends Analyzer {
    override analyze(fen: string, opts: AnalyzeOptions = {}, progress?: (p: AnalysisProgress) => void) {
      return super.analyze(fen, { ...opts, ...(movetime === undefined ? {} : { movetime }) }, progress);
    }
  }
  return { pool, analyzer: new BudgetAnalyzer(pool, undefined, { depth, multipv }) };
}
