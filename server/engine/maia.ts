import { access, stat } from "node:fs/promises";
import { constants } from "node:fs";
import { join, resolve } from "node:path";
import { AppError } from "../../shared/errors";
import { MAIA_RATINGS } from "../../shared/constants";
import type { AnalysisResult, HumanLike } from "../../shared/types";
import { forSide } from "../../shared/winprob";
import { Position } from "../chess/position";
import type { Analyzer } from "./analyze";
import { parseBestMoveLine, parseIdLine } from "./uci-parser";
import { parsePolicyLine } from "./maia-parser";

type Child = Bun.Subprocess<"pipe", "pipe", "ignore">;
interface MaiaConfig { LC0_PATH?: string | undefined; MAIA_WEIGHTS_DIR?: string | undefined; ENGINE_TIMEOUT_MS: number }
const aborted = () => new AppError("aborted", "Maia request aborted");
const unavailable = (message: string) => new AppError("engine_unavailable", `Maia: ${message}`);
export function humanFlags(best: string | undefined, moves: HumanLike["moves"], loss: number): HumanLike["flags"] {
  const flags: HumanLike["flags"] = [];
  const preference = moves.find(m => m.uci === best);
  if (preference && preference.prob < 10) flags.push("hard_to_find");
  if (loss >= 10) flags.push("popular_mistake");
  return flags;
}

export class Maia {
  private child: Child | undefined;
  private rating: number | undefined;
  private weights = new Map<number, string>();
  private name: string | undefined;
  private options = new Set<string>();
  private waiter: { line: (line: string) => void; reject: (error: unknown) => void } | undefined;
  private tail: Promise<void> = Promise.resolve();
  private cache = new Map<string, HumanLike["moves"]>();
  private closed = false;
  private failure: string | undefined;
  constructor(private readonly config: MaiaConfig, private readonly analyzer?: Analyzer) {}
  get engineName() { return this.name; }
  get health() {
    return { available: !!this.child && !this.failure && !this.closed, ratings: [...this.weights.keys()], ...(this.failure ? { error: this.failure } : {}) };
  }
  async start(): Promise<void> {
    if (!this.config.LC0_PATH && !this.config.MAIA_WEIGHTS_DIR) return;
    try {
      if (!this.config.LC0_PATH || !this.config.MAIA_WEIGHTS_DIR) throw unavailable("set both LC0_PATH and MAIA_WEIGHTS_DIR");
      for (const rating of MAIA_RATINGS) {
        const path = resolve(join(this.config.MAIA_WEIGHTS_DIR, `maia-${rating}.pb.gz`));
        try { const file = await stat(path); if (file.isFile() && file.size > 0) { await access(path, constants.R_OK); this.weights.set(rating, path); } } catch { /* An absent rating is not offered. */ }
      }
      if (!this.weights.size) throw unavailable("no readable maia-{1100,1300,1500,1700,1900}.pb.gz files");
      await this.boot(this.weights.has(1500) ? 1500 : this.weights.keys().next().value!);
    } catch (error) { this.failure = String(error); await this.dispose(); }
  }
  private async dispose() {
    const child = this.child; this.child = undefined; this.rating = undefined;
    child?.kill("SIGKILL"); await child?.exited;
  }
  private send(command: string) {
    if (/[\r\n\0]/.test(command)) throw new AppError("bad_request", "Invalid lc0 command");
    if (!this.child) throw unavailable("lc0 is not running; check binary/backend and weights");
    this.child.stdin.write(command + "\n"); this.child.stdin.flush();
  }
  private async boot(rating: number, signal?: AbortSignal) {
    await this.dispose();
    if (this.closed) throw unavailable("service is closed");
    if (signal?.aborted) throw aborted();
    this.name = undefined; this.options.clear();
    const child = Bun.spawn([this.config.LC0_PATH!, "--config=", `--weights=${this.weights.get(rating)!}`,
      "--verbose-move-stats", "--policy-softmax-temp=1", "--noise-epsilon=0", "--temperature=0", "--threads=1"],
      { stdin: "pipe", stdout: "pipe", stderr: "ignore" });
    this.child = child;
    void this.readOutput(child);
    await this.exchange("uci", line => line === "uciok", undefined, signal);
    const version = /^Lc0 v(\d+)\.(\d+)\.(\d+)/i.exec(this.name ?? "");
    if (!version || Number(version[1]) === 0 && (Number(version[2]) < 31 || Number(version[2]) === 31 && Number(version[3]) < 2)) throw unavailable("lc0 v0.31.2+ is required (version-pinned format baseline)");
    for (const option of ["VerboseMoveStats", "WeightsFile"]) if (!this.options.has(option)) throw unavailable(`lc0 does not advertise ${option}`);
    await this.exchange("isready", line => line === "readyok", undefined, signal);
    this.rating = rating; this.failure = undefined;
  }
  private async readOutput(child: Child) {
    let buffer = ""; const decoder = new TextDecoder();
    try {
      for await (const chunk of child.stdout) {
        buffer += decoder.decode(chunk, { stream: true });
        let end: number;
        while ((end = buffer.indexOf("\n")) >= 0) {
          const line = buffer.slice(0, end).trim(); buffer = buffer.slice(end + 1);
          if (this.child !== child) continue;
          const id = parseIdLine(line); if (id?.field === "name") this.name = id.value;
          const option = /^option name (.+?) type /.exec(line); if (option) this.options.add(option[1]!);
          this.waiter?.line(line);
        }
        if (buffer.length > 65536) throw new Error("Oversized lc0 output line");
      }
      await child.exited;
      if (this.child === child) throw new Error("lc0 exited unexpectedly");
    } catch (error) {
      if (this.child === child) {
        this.failure = String(error); this.waiter?.reject(new AppError("engine_crashed", `Maia: ${String(error)}`));
        await this.dispose();
      }
    }
  }
  private exchange(command: string, until: (line: string) => boolean, consume?: (line: string) => void, signal?: AbortSignal, search = false): Promise<void> {
    if (signal?.aborted) return Promise.reject(aborted());
    return new Promise((resolve, reject) => {
      let stopTimer: ReturnType<typeof setTimeout> | undefined, stopped = false;
      const finish = (error?: unknown) => {
        clearTimeout(timer); clearTimeout(stopTimer); signal?.removeEventListener("abort", abort);
        if (this.waiter !== waiter) return;
        this.waiter = undefined;
        if (error) reject(error); else resolve();
      };
      const abort = () => {
        stopped = true;
        if (!search) { void this.dispose(); finish(aborted()); return; }
        try { this.send("stop"); } catch { void this.dispose(); finish(aborted()); return; }
        stopTimer = setTimeout(() => { void this.dispose(); finish(aborted()); }, 250);
      };
      const waiter = { reject: finish, line: (line: string) => {
        try {
          if (until(line)) finish(stopped ? aborted() : undefined);
          else if (!stopped) consume?.(line);
        } catch (error) { void this.dispose(); finish(error); }
      } };
      const timer = setTimeout(() => {
        this.failure = "lc0 timed out; check backend and weights";
        void this.dispose(); finish(new AppError("engine_timeout", this.failure));
      }, this.config.ENGINE_TIMEOUT_MS);
      this.waiter = waiter; signal?.addEventListener("abort", abort, { once: true });
      try { this.send(command); } catch (error) { finish(error); }
    });
  }
  async policy(fen: string, rating: number, signal?: AbortSignal): Promise<HumanLike["moves"]> {
    const position = Position.fromStrictFen(fen), canonical = position.fen();
    if (!(MAIA_RATINGS as readonly number[]).includes(rating)) throw new AppError("bad_request", "Maia rating must be 1100, 1300, 1500, 1700 or 1900");
    if (signal?.aborted) throw aborted();
    if (!this.config.LC0_PATH || !this.config.MAIA_WEIGHTS_DIR) throw unavailable("set LC0_PATH and MAIA_WEIGHTS_DIR");
    if (!this.weights.has(rating) || this.closed) throw unavailable("requested weights are not available");
    const legal = position.legalMoves(); if (!legal.length) return [];
    const key = JSON.stringify([canonical, rating]);
    const cached = this.cache.get(key); if (cached) return structuredClone(cached);
    const previous = this.tail, gate = Promise.withResolvers<void>();
    this.tail = previous.then(() => gate.promise);
    // A cancelled queued request releases its gate without interrupting the active request.
    let onAbort: (() => void) | undefined;
    try {
      await new Promise<void>((resolve, reject) => {
        onAbort = () => reject(aborted());
        signal?.addEventListener("abort", onAbort, { once: true });
        void previous.then(resolve);
      });
      if (onAbort) signal?.removeEventListener("abort", onAbort);
      if (signal?.aborted) throw aborted();
      if (!this.child || this.rating !== rating) await this.boot(rating, signal);
      if (this.closed) throw unavailable("service is closed");
      this.send("ucinewgame");
      await this.exchange("isready", line => line === "readyok", undefined, signal);
      this.send(`position fen ${canonical}`);
      const policies = new Map<string, number>();
      await this.exchange("go nodes 1", line => parseBestMoveLine(line) !== null, line => {
        const policy = parsePolicyLine(line);
        if (!policy) { if (/^info string\s+[a-h][1-8][a-h][1-8]/.test(line)) throw unavailable("unsupported verbose move format"); return; }
        // lc0's verbose formatter uses king-to-rook castling even with orthodox UCI output.
        const move = legal.find(m => m.uci === policy.uci) ?? legal.find(m => m.flags.includes("castle") && m.from + (m.to[0] === "g" ? "h" : "a") + m.to[1] === policy.uci);
        if (!move) throw unavailable("lc0 emitted an illegal policy move");
        policies.set(move.uci, policy.prob);
      }, signal, true);
      if (policies.size !== legal.length) throw unavailable("incomplete legal-move policy; refusing partial probabilities");
      const total = [...policies.values()].reduce((a, b) => a + b, 0);
      if (!total || Math.abs(total - 100) > legal.length * .0051 + .05) throw unavailable("policy probabilities do not sum to approximately 100 percent");
      const result = legal.map(m => ({ uci: m.uci, san: m.san, prob: policies.get(m.uci)! / total * 100 })).sort((a, b) => b.prob - a.prob || a.uci.localeCompare(b.uci));
      this.cache.set(key, result); if (this.cache.size > 256) this.cache.delete(this.cache.keys().next().value!);
      return structuredClone(result);
    } catch (error) {
      if (!(error instanceof AppError && error.code === "aborted")) { this.failure = String(error); await this.dispose(); }
      throw error;
    } finally { if (onAbort) signal?.removeEventListener("abort", onAbort); gate.resolve(); }
  }
  async humanMoves(fen: string, rating: number, signal?: AbortSignal, settings: { depth?: number; multipv?: number } = {}): Promise<HumanLike> {
    const position = Position.fromStrictFen(fen), policies = await this.policy(position.fen(), rating, signal);
    if (!policies.length) return { rating: rating as HumanLike["rating"], moves: [], flags: [] };
    if (!this.analyzer) throw unavailable("Stockfish comparison is unavailable");
    if (this.analyzer.pool.engines.some(e => e.options.threads !== 1)) throw new AppError("bad_request", "Deterministic human comparison requires ENGINE_THREADS=1");
    const opts = { ...settings, exact: true, ...(signal ? { signal } : {}) };
    const root: AnalysisResult = await this.analyzer.analyze(position.fen(), opts);
    const top = policies[0]!;
    const after = await this.analyzer.analyze(position.play(top.uci).fen(), opts);
    if (!root.score || !after.score) throw unavailable("comparison requires before/after engine scores");
    const loss = Math.max(0, forSide(root.score, position.turn).winPct - forSide(after.score, position.turn).winPct);
    return { rating: rating as HumanLike["rating"], ...(root.lines[0] ? { engineBest: root.lines[0].move, depth: root.depth } : {}),
      moves: policies.slice(0, 5).map(m => ({ ...m, prob: Math.floor(m.prob * 10000) / 10000 })), flags: humanFlags(root.lines[0]?.move.uci, policies, loss) };
  }
  async close() {
    this.closed = true; this.waiter?.reject(aborted()); await this.dispose(); await this.tail;
  }
}
