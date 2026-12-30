import { AppError } from "../../shared/errors";
import type { EnginePriority } from "../../shared/types";
import { UciProcess } from "./uci-process";

type Job = { priority: EnginePriority; live: boolean; signal?: AbortSignal; cleanup: () => void; reject: (error: unknown) => void; start: (engine: UciProcess) => void };
export class EnginePool {
  private readonly leased = new Map<UciProcess, EnginePriority>();
  private readonly queue: Job[] = [];
  private timer: ReturnType<typeof setInterval> | undefined;
  private closed = false;
  /** Holds the live board's warm hash: live searches return to it, other work uses another free engine when there is one. */
  private liveEngine: UciProcess | undefined;
  constructor(readonly engines: readonly UciProcess[]) {
    if (!engines.length) throw new Error("Engine pool must have at least one process");
  }
  get size() { return this.engines.filter(e => e.state !== "dead" && e.state !== "starting").length; }
  get busy() { return this.leased.size; }
  get name() { return this.engines.find(e => e.name)?.name ?? null; }
  get version() { return this.engines.find(e => e.version)?.version ?? null; }
  get state() {
    if (this.engines.some(e => e.state === "stopping")) return "stopping" as const;
    if (this.busy) return "searching" as const;
    if (this.engines.some(e => e.state === "idle")) return "idle" as const;
    return this.engines.some(e => e.state === "starting") ? "starting" as const : "dead" as const;
  }
  async start() {
    const results = await Promise.allSettled(this.engines.map(e => e.start()));
    if (!this.size) throw (results.find(r => r.status === "rejected") as PromiseRejectedResult).reason;
  }
  run<T>(priority: EnginePriority, task: (engine: UciProcess) => Promise<T>, signal?: AbortSignal, live = false): Promise<T> {
    if (![0, 1, 2].includes(priority)) return Promise.reject(new AppError("bad_request", "Invalid engine priority"));
    if (signal?.aborted) return Promise.reject(new AppError("aborted", "Analysis aborted"));
    if (this.closed) return Promise.reject(new AppError("engine_unavailable", "Engine pool is closed"));
    return new Promise<T>((resolve, reject) => {
      const abort = () => {
        const index = this.queue.indexOf(job);
        if (index >= 0) { this.queue.splice(index, 1); job.cleanup(); reject(new AppError("aborted", "Queued analysis aborted")); this.pump(); }
      };
      const job: Job = {
        priority, live, ...(signal ? { signal } : {}), reject,
        cleanup: () => signal?.removeEventListener("abort", abort),
        start: engine => {
          job.cleanup();
          this.leased.set(engine, priority);
          const stop = () => { void engine.stop().catch(() => {}); };
          signal?.addEventListener("abort", stop, { once: true });
          void (async () => {
            let value: T | undefined, failure: unknown, failed = false;
            try {
              if (signal?.aborted) throw new AppError("aborted", "Analysis aborted");
              const result = await task(engine);
              if (signal?.aborted) throw new AppError("aborted", "Analysis aborted");
              value = result;
            } catch (error) { failed = true; failure = error; }
            finally {
              // A caller throwing from its task must never release a still-searching process.
              await engine.stop().catch(() => {});
              signal?.removeEventListener("abort", stop);
              this.leased.delete(engine);
              this.pump();
            }
            if (failed) reject(failure); else resolve(value as T);
          })();
        },
      };
      signal?.addEventListener("abort", abort, { once: true });
      this.queue.push(job);
      this.queue.sort((a, b) => a.priority - b.priority);
      this.pump();
    });
  }
  private pump() {
    if (this.timer) { clearInterval(this.timer); this.timer = undefined; }
    if (!this.queue.length) return;
    if (this.closed || !this.engines.some(e => e.state !== "dead" || e.recovering)) {
      for (const job of this.queue.splice(0)) { job.cleanup(); job.reject(new AppError("engine_unavailable", "Stockfish unavailable; check STOCKFISH_PATH and run bun run doctor")); }
      return;
    }
    for (;;) {
      const idle = this.engines.filter(e => !this.leased.has(e) && e.state === "idle");
      if (!idle.length) break;
      // The previous live search is draining after its stop: wait those few milliseconds for the warm engine.
      const draining = this.liveEngine?.state === "stopping";
      const reviews = [...this.leased.values()].filter(p => p === 1).length;
      const index = this.queue.findIndex(job => !(job.live && draining) && (job.priority !== 1 || this.engines.length === 1 || reviews < this.engines.length - 1));
      if (index < 0) break;
      const job = this.queue.splice(index, 1)[0]!;
      const engine = idle.find(e => (e === this.liveEngine) === job.live) ?? idle[0]!;
      if (job.live) this.liveEngine = engine;
      job.start(engine);
    }
    if (this.queue.length) this.timer = setInterval(() => this.pump(), 25);
  }
  async kill() {
    this.closed = true;
    this.pump();
    await Promise.all(this.engines.map(e => e.kill()));
  }
}
