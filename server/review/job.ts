import { AppError } from "../../shared/errors";
import type { Game, Review, ReviewPly, ReviewRequest } from "../../shared/types";
import type { Analyzer } from "../engine/analyze";
import { Position } from "../chess/position";
import { classifyAnalysis } from "../facts/classify";
import { gameAccuracy, moveAccuracy } from "./accuracy";

type Storage = {
  get(id: string): Review;
  create(game: Game, options: ReviewRequest): Review;
  update(id: string, status: Review["status"], accuracy: Review["accuracy"], error?: string | null): void;
  addPly(id: string, ply: ReviewPly, accuracy: Review["accuracy"]): void;
};
type ReviewEvent = { event: "progress"; data: Review["progress"] } | { event: "move"; data: ReviewPly } | { event: "done"; data: Review };
export class ReviewJobs {
  private active = new Map<string, { controller: AbortController; work: Promise<void> }>();
  private listeners = new Map<string, Set<(event: ReviewEvent) => void>>();
  constructor(private readonly analyzer: Analyzer, readonly storage: Storage) {}
  start(game: Game, options: ReviewRequest): Review {
    const review = this.storage.create(game, options), controller = new AbortController();
    // Defer until registered, including when every position is already cached.
    const work = Promise.resolve().then(() => this.run(review.id, game, options, controller.signal)).finally(() => this.active.delete(review.id));
    this.active.set(review.id, { controller, work });
    return review;
  }
  private emit(id: string, event: ReviewEvent) { for (const listener of this.listeners.get(id) ?? []) listener(event); }
  private async run(id: string, game: Game, options: ReviewRequest, signal: AbortSignal) {
    const plies: ReviewPly[] = [];
    try {
      this.storage.update(id, "running", gameAccuracy(plies));
      this.emit(id, { event: "progress", data: { done: 0, total: game.plies.length } });
      const settings = { depth: options.depth, multipv: options.multipv, exact: true, priority: 1 as const, signal };
      let before = await this.analyzer.analyze(game.initialFen, settings);
      for (const entry of game.plies) {
        if (signal.aborted) throw new AppError("aborted", "Review cancelled");
        const after = await this.analyzer.analyze(entry.fenAfter, settings), position = Position.fromStrictFen(entry.fenBefore);
        const move = position.legalMoves().find(m => m.uci === entry.uci)!;
        if (!before.lines[0]) throw new Error("A game cannot continue after a terminal position");
        const assessment = classifyAnalysis(before, after, move, position.turn);
        const ply: ReviewPly = { ...entry, color: position.turn, move, ...assessment, accuracy: moveAccuracy(assessment.loss), bestMove: before.lines[0].move,
          tags: assessment.flags.includes("missed_mate") ? ["missed_mate"] : assessment.loss >= 5 ? ["positional"] : [], analysis: before, afterAnalysis: after };
        if (signal.aborted) throw new AppError("aborted", "Review cancelled");
        plies.push(ply); this.storage.addPly(id, ply, gameAccuracy(plies));
        this.emit(id, { event: "move", data: ply });
        this.emit(id, { event: "progress", data: { done: plies.length, total: game.plies.length } });
        before = after;
      }
      if (signal.aborted) throw new AppError("aborted", "Review cancelled");
      this.storage.update(id, "done", gameAccuracy(plies));
    } catch (error) {
      this.storage.update(id, signal.aborted ? "cancelled" : "failed", gameAccuracy(plies), signal.aborted ? null : error instanceof Error ? error.message : String(error));
    }
    this.emit(id, { event: "done", data: this.storage.get(id) });
  }
  async cancel(id: string) {
    this.storage.get(id);
    const job = this.active.get(id); job?.controller.abort(); await job?.work;
  }
  async close() { for (const job of this.active.values()) job.controller.abort(); await Promise.all([...this.active.values()].map(job => job.work)); }
  async *events(id: string, signal: AbortSignal): AsyncGenerator<ReviewEvent> {
    const queue: ReviewEvent[] = []; let wake = () => {};
    const listener = (event: ReviewEvent) => { queue.push(event); wake(); };
    const listeners = this.listeners.get(id) ?? new Set(); this.listeners.set(id, listeners); listeners.add(listener);
    const abort = () => wake(); signal.addEventListener("abort", abort);
    try {
      const review = this.storage.get(id);
      yield { event: "progress", data: review.progress };
      for (const ply of review.plies) yield { event: "move", data: ply };
      if (!["queued", "running"].includes(review.status)) { yield { event: "done", data: review }; return; }
      while (!signal.aborted) {
        if (!queue.length) { await new Promise<void>(resolve => { wake = resolve; }); continue; }
        const item = queue.shift()!; yield item;
        if (item.event === "done") return;
      }
    } finally {
      signal.removeEventListener("abort", abort); listeners.delete(listener);
      if (!listeners.size) { this.listeners.delete(id); if (signal.aborted) await this.cancel(id); }
    }
  }
}
