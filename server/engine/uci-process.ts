import { AppError } from "../../shared/errors";
import type { BestMoveRecord, InfoRecord, UciState } from "../../shared/types";
import { canonicalEngineFen } from "../chess/fen";
import { parseBestMoveLine, parseIdLine, parseInfoLine, stockfishVersion } from "./uci-parser";

interface UciOptions {
  threads?: number;
  hashMb?: number;
  timeoutMs?: number;
  handshakeTimeoutMs?: number;
  args?: string[];
}
export type GoParameters = ({ depth: number; movetime?: never } | { movetime: number; depth?: never }) & {
  multipv?: number;
  fresh?: boolean;
  /** Internal prep override: zero waits for depth completion or explicit cancellation. */
  timeoutMs?: number;
  nodes?: number;
};
function deferred<T>() {
  const result = Promise.withResolvers<T>();
  // A process may exit synchronously before its caller gets to await the promise.
  void result.promise.catch(() => {});
  return result;
}
type ActiveSearch = {
  result: ReturnType<typeof deferred<BestMoveRecord>>;
  drained: ReturnType<typeof deferred<void>>;
  onInfo: (info: InfoRecord) => void;
  timer: ReturnType<typeof setTimeout> | undefined;
  sent: boolean;
  stopped: boolean;
  error?: Error;
  cleanup: () => void;
};
type Child = Bun.Subprocess<"pipe", "pipe", "ignore">;

export class UciProcess {
  private currentState: UciState = "dead";
  private child: Child | undefined;
  private readonly children = new Set<Child>();
  private waiter: { token: string; result: ReturnType<typeof deferred<void>> } | undefined;
  private active: ActiveSearch | undefined;
  private recovery: Promise<void> | undefined;
  private wakeRecovery: (() => void) | undefined;
  private closed = false;
  private started = false;
  private engineName: string | null = null;
  private readonly supportedOptions = new Set<string>();
  readonly options: Required<Omit<UciOptions, "args">> & { args: string[] };

  constructor(readonly path: string, options: UciOptions = {}) {
    this.options = {
      threads: options.threads ?? 1, hashMb: options.hashMb ?? 64,
      timeoutMs: options.timeoutMs ?? 30000, handshakeTimeoutMs: options.handshakeTimeoutMs ?? 5000,
      args: options.args ?? [],
    };
    for (const [key, value] of Object.entries(this.options)) {
      if (key !== "args" && (!Number.isSafeInteger(value) || Number(value) < 1)) {
        throw new AppError("bad_request", `Invalid UCI option: ${key}`);
      }
    }
  }

  get state() { return this.currentState; }
  get recovering() { return this.recovery !== undefined; }
  get name() { return this.engineName; }
  get version() { return this.engineName ? stockfishVersion(this.engineName) : null; }
  get optionNames(): ReadonlySet<string> { return this.supportedOptions; }

  static async start(path: string, options: UciOptions = {}): Promise<UciProcess> {
    const engine = new UciProcess(path, options);
    await engine.start();
    return engine;
  }

  async start(): Promise<void> {
    if (this.closed) throw new AppError("engine_unavailable", "Engine has been closed");
    if (this.recovery) return this.recovery;
    if (this.state !== "dead") throw new AppError("bad_request", "Engine is already started");
    await this.boot();
    this.started = true;
  }

  private async boot(): Promise<void> {
    this.currentState = "starting";
    this.engineName = null;
    this.supportedOptions.clear();
    try {
      const child = Bun.spawn([this.path, ...this.options.args], { stdin: "pipe", stdout: "pipe", stderr: "ignore" });
      this.child = child;
      this.children.add(child);
      void child.exited.then(() => this.children.delete(child));
      void this.readOutput(child);
      await this.commandAndWait("uci", "uciok");
      if (!this.name) throw new AppError("engine_unavailable", "Engine did not send id name");
      this.send(`setoption name Threads value ${this.options.threads}`);
      this.send(`setoption name Hash value ${this.options.hashMb}`);
      this.send("setoption name UCI_ShowWDL value true");
      await this.commandAndWait("isready", "readyok");
      if (this.closed) throw new AppError("aborted", "Engine closed during startup");
      this.currentState = "idle";
    } catch (error) {
      const failure = error instanceof AppError ? error : new AppError("engine_unavailable", `Cannot start ${this.path}: ${String(error)}`);
      this.fail(failure, false);
      throw failure;
    }
  }

  private send(command: string): void {
    if (/[\r\n\0]/.test(command)) throw new AppError("bad_request", "UCI command must be a single line");
    if (!this.child) throw new AppError("engine_unavailable", "Engine is not running");
    this.child.stdin.write(`${command}\n`);
    this.child.stdin.flush();
  }

  private async commandAndWait(command: string, token: string): Promise<void> {
    if (this.waiter) throw new AppError("internal", "Overlapping UCI handshake");
    const waiter = { token, result: deferred<void>() };
    this.waiter = waiter;
    const timer = setTimeout(() => waiter.result.reject(new AppError("engine_timeout", `Engine did not send ${token}`)), this.options.handshakeTimeoutMs);
    try {
      this.send(command);
      await waiter.result.promise;
    } finally {
      clearTimeout(timer);
      if (this.waiter === waiter) this.waiter = undefined;
    }
  }

  private async readOutput(child: Child): Promise<void> {
    const reader = child.stdout.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        let newline: number;
        while ((newline = buffer.indexOf("\n")) !== -1) {
          const line = buffer.slice(0, newline).trim();
          buffer = buffer.slice(newline + 1);
          if (this.child === child) this.onLine(line);
        }
        if (buffer.length > 1024 * 1024) throw new Error("Oversized UCI output line");
      }
      buffer += decoder.decode();
      if (buffer.trim() && this.child === child) this.onLine(buffer.trim());
      await child.exited;
      if (this.child === child) this.fail(new AppError("engine_crashed", "Stockfish exited unexpectedly"));
    } catch (error) {
      if (this.child === child) this.fail(new AppError("engine_crashed", `Cannot read Stockfish output: ${String(error)}`));
    } finally {
      reader.releaseLock();
    }
  }

  private onLine(line: string): void {
    const id = parseIdLine(line);
    if (id?.field === "name") this.engineName = id.value;
    const option = /^option name (.+?) type /.exec(line);
    if (option) this.supportedOptions.add(option[1]!);
    if (this.waiter?.token === line) this.waiter.result.resolve();
    const active = this.active;
    if (!active?.sent) return;
    const bestmove = parseBestMoveLine(line);
    if (bestmove) { this.finish(bestmove); return; }
    const info = parseInfoLine(line);
    if (info && !active.stopped) {
      try { active.onInfo(info); }
      catch (error) {
        active.error = error instanceof Error ? error : new Error(String(error));
        void this.stop().catch(() => {});
      }
    }
  }

  async search(fen: string, go: GoParameters, onInfo: (info: InfoRecord) => void = () => {}, signal?: AbortSignal): Promise<BestMoveRecord> {
    const canonicalFen = canonicalEngineFen(fen);
    const limit = go.movetime ?? go.depth;
    const multipv = go.multipv ?? 3;
    if (!Number.isSafeInteger(limit) || limit! < 1 || (go.depth !== undefined && go.depth > 30) ||
        (go.depth !== undefined && go.movetime !== undefined) || !Number.isInteger(multipv) || multipv < 1 || multipv > 5) {
      throw new AppError("bad_request", "Invalid engine search parameters");
    }
    if (go.nodes !== undefined && (!Number.isSafeInteger(go.nodes) || go.nodes < 1 || go.nodes > 100000000)) throw new AppError("bad_request", "Invalid node budget");
    if (go.timeoutMs !== undefined && (!Number.isSafeInteger(go.timeoutMs) || go.timeoutMs < 0)) throw new AppError("bad_request", "Invalid search timeout");
    if (signal?.aborted) throw new AppError("aborted", "Search aborted");
    if (this.recovery) await this.recovery;
    if (this.state !== "idle") throw new AppError(this.state === "dead" ? "engine_unavailable" : "bad_request", `Engine is ${this.state}`);
    if (signal?.aborted) throw new AppError("aborted", "Search aborted");
    this.currentState = "searching";
    const timeoutMs = go.timeoutMs ?? (go.movetime === undefined ? this.options.timeoutMs : Math.max(this.options.timeoutMs, go.movetime + 5000));
    const active: ActiveSearch = {
      result: deferred<BestMoveRecord>(), drained: deferred<void>(), onInfo,
      timer: timeoutMs === 0 ? undefined : setTimeout(() => this.fail(new AppError("engine_timeout", "Stockfish search timed out")), timeoutMs),
      sent: false, stopped: false, cleanup: () => {},
    };
    this.active = active;
    const abort = () => {
      active.error = new AppError("aborted", "Search aborted");
      void this.stop().catch(() => {});
    };
    signal?.addEventListener("abort", abort, { once: true });
    active.cleanup = () => signal?.removeEventListener("abort", abort);
    try {
      if (go.fresh) {
        this.send("ucinewgame");
        await this.commandAndWait("isready", "readyok");
      }
      if (this.active !== active) return await active.result.promise;
      if (active.stopped) this.finish({ bestmove: null });
      else {
        this.send(`setoption name MultiPV value ${multipv}`);
        this.send(`position fen ${canonicalFen}`);
        active.sent = true;
        this.send((go.movetime !== undefined ? `go movetime ${go.movetime}` : `go depth ${go.depth}`) + (go.nodes ? ` nodes ${go.nodes}` : ""));
      }
    } catch (error) {
      if (this.active === active) this.fail(error instanceof AppError ? error : new AppError("engine_crashed", String(error)));
    }
    return active.result.promise;
  }

  async stop(): Promise<void> {
    const active = this.active;
    if (!active) return;
    if (!active.stopped) {
      active.stopped = true;
      this.currentState = "stopping";
      if (active.sent) {
        try { this.send("stop"); }
        catch (error) { this.fail(new AppError("engine_crashed", String(error))); }
      }
    }
    await active.drained.promise;
  }

  private finish(result: BestMoveRecord): void {
    const active = this.active;
    if (!active) return;
    clearTimeout(active.timer);
    active.cleanup();
    this.active = undefined;
    this.currentState = "idle";
    if (active.error) active.result.reject(active.error);
    else active.result.resolve(result);
    active.drained.resolve();
  }

  private fail(error: AppError, recover = true): void {
    this.currentState = "dead";
    const child = this.child;
    this.child = undefined;
    child?.kill("SIGKILL");
    this.waiter?.result.reject(error);
    this.waiter = undefined;
    if (this.active) {
      clearTimeout(this.active.timer);
      this.active.cleanup();
      this.active.result.reject(error);
      this.active.drained.reject(error);
      this.active = undefined;
    }
    if (recover && this.started && !this.closed && !this.recovery) {
      this.recovery = this.respawn().finally(() => { this.recovery = undefined; });
      void this.recovery.catch(() => {});
    }
  }

  private async respawn(): Promise<void> {
    for (const delay of [1000, 2000, 4000]) {
      await new Promise<void>(resolve => {
        const timer = setTimeout(resolve, delay);
        this.wakeRecovery = () => { clearTimeout(timer); resolve(); };
      });
      this.wakeRecovery = undefined;
      if (this.closed) return;
      try { await this.boot(); return; }
      catch { /* Retry startup, up to the specified backoff limit. */ }
    }
    throw new AppError("engine_unavailable", "Stockfish failed to restart after 1, 2 and 4 seconds");
  }

  async kill(): Promise<void> {
    this.closed = true;
    this.wakeRecovery?.();
    const children = [...this.children];
    this.fail(new AppError("aborted", "Engine closed"), false);
    await Promise.all(children.map(child => child.exited));
    await this.recovery?.catch(() => {});
  }
}
