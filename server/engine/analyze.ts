import { AppError } from "../../shared/errors";
import type { AnalysisProgress, AnalysisResult, AnalyzeOptions, InfoRecord, Line, Score } from "../../shared/types";
import { forSide, winPct } from "../../shared/winprob";
import { Position } from "../chess/position";
import type { AnalysisCache } from "./cache";
import type { EnginePool } from "./pool";

const aborted = () => new AppError("aborted", "Analysis aborted");
export class Analyzer {
  constructor(readonly pool: EnginePool, private readonly cache?: AnalysisCache, private readonly defaults = { depth: 18, multipv: 3 }) {}

  async analyze(fen: string, opts: AnalyzeOptions = {}, onProgress?: (progress: AnalysisProgress) => void): Promise<AnalysisResult> {
    const depth = opts.depth ?? this.defaults.depth, multipv = opts.multipv ?? this.defaults.multipv;
    if (!Number.isInteger(depth) || depth < 1 || depth > 30 || !Number.isInteger(multipv) || multipv < 1 || multipv > 5 ||
      (opts.movetime !== undefined && (!Number.isSafeInteger(opts.movetime) || opts.movetime < 1 || opts.movetime > 30000))) {
      throw new AppError("bad_request", "Invalid analysis options");
    }
    if (opts.nodeLimit !== undefined && (!Number.isSafeInteger(opts.nodeLimit) || opts.nodeLimit < 1 || opts.nodeLimit > 100000000)) throw new AppError("bad_request", "Invalid node budget");
    if (opts.signal?.aborted) throw aborted();
    const pos = Position.fromStrictFen(fen);
    const canonical = pos.fen(), status = pos.status();
    const base: AnalysisResult = { fen: canonical, depth: 0, multipv, engine: this.pool.name ?? "unavailable", terminal: null, winner: null, score: null, lines: [], evidence: null };
    if (status.checkmate || status.stalemate) {
      const winner = status.checkmate ? pos.turn === "w" ? "b" : "w" : null;
      return { ...base, terminal: status.checkmate ? "checkmate" : "stalemate", winner,
        score: { cp: status.stalemate ? 0 : null, mate: status.checkmate ? 0 : null, winPct: winner === "w" ? 100 : winner === "b" ? 0 : 50 } };
    }
    // Include engine options and the result format in the cache namespace, not just its advertised name.
    const identity = JSON.stringify([this.pool.name, this.pool.engines[0]!.options.threads, this.pool.engines[0]!.options.hashMb, "analysis-v1", ...(opts.exact ? ["exact", depth, multipv] : []), ...(opts.nodeLimit ? ["nodes", opts.nodeLimit] : [])]);
    // The live board searches with the hash left by the previous move, so its results depend on what was looked at before:
    // they get their own namespace, and repeatable work (reviews, evidence) never reads them. The reverse is fine.
    const live = !!opts.live && !opts.exact, liveIdentity = JSON.stringify([identity, "live"]);
    const cached = opts.movetime === undefined && opts.nodeLimit === undefined
      ? this.cache?.get(canonical, identity, depth, multipv) ?? (live ? this.cache?.get(canonical, liveIdentity, depth, multipv) : null) : null;
    if (cached) return cached;
    const expected = Math.min(multipv, pos.legalMoves().length);
    const latest = new Map<number, InfoRecord>();
    const depths = new Map<number, Map<number, InfoRecord>>();
    const emitted = new Set<number>();
    const line = (info: InfoRecord): Line => {
      let current = pos;
      const pvSan: string[] = [];
      const first = pos.legalMoves().find(m => m.uci === info.pv[0]);
      if (!first) throw new AppError("engine_crashed", "Engine returned an illegal first PV move");
      for (const uci of info.pv) {
        const move = current.legalMoves().find(m => m.uci === uci);
        if (!move) throw new AppError("engine_crashed", "Engine returned an illegal PV continuation");
        pvSan.push(move.san);
        current = current.play(uci);
      }
      const stm: Score = { cp: info.score.cp ?? null, mate: info.score.mate ?? null, winPct: winPct(info.score, info.wdl), ...(info.wdl ? { wdl: info.wdl } : {}) };
      return { rank: info.multipv, move: first, score: forSide(stm, pos.turn), depth: info.depth, pvUci: [...info.pv], pvSan };
    };
    const ordered = (records: Map<number, InfoRecord>) => [...records.values()].sort((a, b) => a.multipv - b.multipv).map(line);
    const result = await this.pool.run(opts.priority ?? 0, async engine => {
      await engine.search(canonical, {
        ...(opts.movetime === undefined ? { depth } : { movetime: opts.movetime }), multipv,
        ...(opts.nodeLimit === undefined ? {} : { nodes: opts.nodeLimit }),
        ...(opts.searchTimeoutMs === undefined ? {} : { timeoutMs: opts.searchTimeoutMs }),
        // Other depth searches start with a clean hash, independent of the pool slot's previous task.
        fresh: live ? false : opts.movetime === undefined ? true : opts.fresh ?? true,
      }, info => {
        if (info.bound || info.multipv > expected) return;
        const previous = latest.get(info.multipv);
        if (!previous || info.depth >= previous.depth) latest.set(info.multipv, info);
        let records = depths.get(info.depth);
        if (!records) { records = new Map(); depths.set(info.depth, records); }
        records.set(info.multipv, info);
        if (info.depth >= 6 && records.size === expected && !emitted.has(info.depth)) {
          emitted.add(info.depth);
          onProgress?.({ depth: info.depth, lines: ordered(records), nps: info.nps ?? 0, elapsedMs: info.timeMs ?? 0 });
        }
      }, opts.signal);
      if (opts.signal?.aborted) throw aborted();
      if (latest.size !== expected) throw new AppError("engine_crashed", "Engine finished without all requested PV lines");
      const lines = ordered(latest);
      return { ...base, engine: engine.name!, depth: Math.min(...lines.map(l => l.depth)), lines, score: lines[0]!.score };
    }, opts.signal, live);
    if (opts.movetime === undefined && opts.nodeLimit === undefined && result.depth >= depth) this.cache?.put(live ? liveIdentity : identity, result);
    return result;
  }

  async *analyzeStream(fen: string, opts: AnalyzeOptions = {}): AsyncGenerator<AnalysisProgress | AnalysisResult> {
    const controller = new AbortController();
    const signal = opts.signal ? AbortSignal.any([opts.signal, controller.signal]) : controller.signal;
    const queue: AnalysisProgress[] = [];
    let wake = () => {}, finished = false;
    let result: AnalysisResult | undefined, failure: unknown;
    const work = this.analyze(fen, { ...opts, signal }, progress => { queue.push(progress); wake(); })
      .then(value => { result = value; }, error => { failure = error; })
      .finally(() => { finished = true; wake(); });
    let last = -Infinity;
    try {
      while (!finished || queue.length) {
        if (signal.aborted) throw aborted();
        if (!queue.length) { await new Promise<void>(resolve => { wake = resolve; }); continue; }
        const delay = Math.max(0, 100 - (performance.now() - last));
        if (delay) await new Promise<void>(resolve => {
          const done = () => { clearTimeout(timer); signal.removeEventListener("abort", done); resolve(); };
          const timer = setTimeout(done, delay);
          signal.addEventListener("abort", done, { once: true });
        });
        if (signal.aborted) throw aborted();
        last = performance.now();
        yield queue.shift()!;
      }
      if (failure) throw failure;
      if (signal.aborted) throw aborted();
      yield result!;
    } finally { controller.abort(); await work; }
  }
}
