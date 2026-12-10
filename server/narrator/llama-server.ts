import { requireModelMemory } from "./memory";
import { createServer } from "node:net";
import { assertDirectLocalRequests, LocalChatClient, type ChatMessage, type GenerationOptions, type ModelRuntime } from "./client";
import { inspectModel, llamaBuild, type ModelEntry } from "./models";

interface RuntimeConfig {
  LLAMA_SERVER_PATH: string; NARRATOR_MODEL_PATH: string; NARRATOR_CTX: number; NARRATOR_THREADS: number;
  NARRATOR_GPU_LAYERS: number; NARRATOR_PORT: number; NARRATOR_IDLE_MINUTES: number;
}
async function freePort(): Promise<number> {
  const server = createServer();
  return new Promise((ok, fail) => { server.once("error", fail); server.listen(0, "127.0.0.1", () => {
    const address = server.address();
    server.close(error => error ? fail(error) : ok(typeof address === "object" && address ? address.port : 0));
  }); });
}
const delay = (ms: number, signal: AbortSignal) => new Promise<void>((ok, fail) => {
  signal.throwIfAborted();
  const abort = () => { clearTimeout(timer); fail(signal.reason); };
  const timer = setTimeout(() => { signal.removeEventListener("abort", abort); ok(); }, ms);
  signal.addEventListener("abort", abort, { once: true });
});
export class LlamaServer implements ModelRuntime {
  state = "idle"; modelHash = "unavailable"; loadMs = 0; peakMemoryBytes: number | null = null;
  version: string | null = null;
  error: string | undefined;
  private child: ReturnType<typeof Bun.spawn> | undefined;
  private client: LocalChatClient | undefined;
  private starting: Promise<void> | undefined;
  private lifecycle = new AbortController();
  private idle: ReturnType<typeof setTimeout> | undefined;
  private memory: ReturnType<typeof setInterval> | undefined;
  private crashes = 0;
  private active = 0;
  private waiters = 0;
  private closed = false;
  constructor(public config: RuntimeConfig, private readonly dependencies: { manifest?: () => Promise<ModelEntry[]>; inspect?: (path: string, signal: AbortSignal) => Promise<{ hash: string; minLlamaCpp: string | null; architecture: string }>; freeMemory?: () => number; loadTimeoutMs?: number } = {}) {}
  private touch() {
    clearTimeout(this.idle);
    if (!this.active && this.child) {
      this.idle = setTimeout(() => { void this.stop(); }, this.config.NARRATOR_IDLE_MINUTES * 60000);
      this.idle.unref();
    }
  }
  private async sampleMemory() {
    const child = this.child; if (!child) return;
    // ps reports resident KiB on both supported Unix platforms; sampling is best effort.
    try {
      const sample = Bun.spawn(["ps", "-o", "rss=", "-p", String(child.pid)], { stdout: "pipe", stderr: "ignore" });
      const rss = Number((await new Response(sample.stdout).text()).trim()) * 1024;
      await sample.exited;
      if (Number.isFinite(rss) && rss > 0) this.peakMemoryBytes = Math.max(this.peakMemoryBytes ?? 0, rss);
    } catch { /* Memory telemetry is unavailable on this platform. */ }
  }
  async ensureReady(signal: AbortSignal): Promise<void> {
    signal.throwIfAborted();
    if (this.closed) throw new Error("Narrator runtime is closed");
    if (this.state === "template") throw new Error(this.error ?? "Narrator disabled for this session");
    if (this.child && this.state === "ready") { this.touch(); return; }
    if (!this.starting) {
      this.lifecycle = new AbortController();
      this.starting = this.startWithRecovery(this.lifecycle.signal).finally(() => { this.starting = undefined; });
    }
    // One caller cancelling must not kill another caller's shared cold start.
    this.waiters++;
    try {
      await new Promise<void>((ok, fail) => {
        const abort = () => fail(signal.reason);
        signal.addEventListener("abort", abort, { once: true });
        this.starting!.then(ok, fail).finally(() => signal.removeEventListener("abort", abort));
        if (signal.aborted) abort();
      });
    } finally {
      this.waiters--;
      if (!this.waiters && signal.aborted && this.state === "loading_model") this.lifecycle.abort();
    }
    signal.throwIfAborted(); this.touch();
  }
  private async startWithRecovery(signal: AbortSignal) {
    try { await this.start(signal); }
    catch (error) {
      if (signal.aborted || this.crashes !== 1 || !(error instanceof Error) || !error.message.startsWith("Model server exited during load")) throw error;
      await this.start(signal);
    }
  }
  private async start(signal: AbortSignal) {
    const start = performance.now(); this.state = "loading_model";
    try {
      assertDirectLocalRequests();
      const file = Bun.file(this.config.NARRATOR_MODEL_PATH);
      if (!await file.exists()) throw new Error(`Missing model: ${this.config.NARRATOR_MODEL_PATH}. Using template mode.`);
      requireModelMemory(file.size, this.dependencies.freeMemory ? { availableBytes: this.dependencies.freeMemory(), method: "os.freemem" } : undefined);
      const model = await (this.dependencies.inspect ? this.dependencies.inspect(this.config.NARRATOR_MODEL_PATH, signal) : inspectModel(this.config.NARRATOR_MODEL_PATH, signal, this.dependencies.manifest));
      this.modelHash = model.hash;
      signal.throwIfAborted();
      const version = Bun.spawn([this.config.LLAMA_SERVER_PATH, "--version"], { stdout: "pipe", stderr: "pipe" });
      const timer = setTimeout(() => version.kill("SIGKILL"), 15000);
      const [out, err, code] = await Promise.all([new Response(version.stdout).text(), new Response(version.stderr).text(), version.exited]).finally(() => clearTimeout(timer));
      this.version = (out + "\n" + err).split("\n").find(line => /^version:/i.test(line.trim()))?.trim() ?? null;
      if (code !== 0) throw new Error(`llama-server --version failed: ${err.slice(-1000)}`);
      if (model.minLlamaCpp && llamaBuild(out + err) < Number(model.minLlamaCpp.slice(1))) throw new Error(`Model requires llama.cpp ${model.minLlamaCpp} or newer (${model.architecture})`);
      signal.throwIfAborted();
      const port = this.config.NARRATOR_PORT || await freePort();
      const args = [this.config.LLAMA_SERVER_PATH, "-m", this.config.NARRATOR_MODEL_PATH, "--offline", "--host", "127.0.0.1", "--port", String(port), "--ctx-size", String(this.config.NARRATOR_CTX), "--threads", String(this.config.NARRATOR_THREADS), "--parallel", "1", "--n-gpu-layers", String(this.config.NARRATOR_GPU_LAYERS)];
      const child = Bun.spawn(args, { stdout: "ignore", stderr: "pipe" }); this.child = child;
      let loadError = "";
      void (async () => { for await (const chunk of child.stderr) loadError = (loadError + new TextDecoder().decode(chunk)).slice(-8000); })().catch(() => {});
      void child.exited.then(() => {
        if (this.child !== child) return;
        this.child = undefined; this.client = undefined; clearInterval(this.memory); clearTimeout(this.idle);
        this.crashes++; this.state = this.crashes >= 2 ? "template" : "idle";
        this.error = "Model server exited; a second crash disables it for this session";
      });
      const url = `http://127.0.0.1:${port}`;
      const deadline = AbortSignal.any([signal, AbortSignal.timeout(this.dependencies.loadTimeoutMs ?? 120000)]);
      while (true) {
        deadline.throwIfAborted();
        if (this.child !== child) throw new Error(`Model server exited during load (${model.architecture}, installed ${this.version ?? "unknown build"}). ${loadError.trim() || "No loader diagnostic."} ${model.minLlamaCpp ? `Needs ${model.minLlamaCpp} or newer.` : "Architecture minimum build is unknown; use a llama.cpp build supporting this architecture."}`);
        try {
          const response = await fetch(`${url}/health`, { signal: AbortSignal.any([deadline, AbortSignal.timeout(1000)]), redirect: "error" });
          if (response.ok && (await response.json()).status === "ok") break;
          await response.body?.cancel();
        } catch { deadline.throwIfAborted(); }
        await delay(100, deadline);
      }
      this.client = new LocalChatClient(url); this.state = "ready"; this.error = undefined;
      this.loadMs = performance.now() - start;
      await this.sampleMemory(); this.memory = setInterval(() => { void this.sampleMemory(); }, 500); this.memory.unref();
      this.touch();
    } catch (error) {
      const child = this.child; this.child = undefined; if (child) { child.kill(); await child.exited; }
      this.state = signal.aborted ? "idle" : "template";
      this.error = signal.aborted ? undefined : error instanceof Error ? error.message : String(error); throw error;
    }
  }
  async *generate(messages: ChatMessage[], options: GenerationOptions, signal: AbortSignal) {
    this.active++; clearTimeout(this.idle);
    try {
      await this.ensureReady(signal);
      for await (const text of this.client!.generate(messages, options, signal)) yield text;
    } finally { this.active--; this.touch(); }
  }
  async stop() {
    this.lifecycle.abort(); clearTimeout(this.idle); clearInterval(this.memory);
    const child = this.child; this.child = undefined; this.client = undefined;
    if (child) {
      child.kill(); const kill = setTimeout(() => child.kill("SIGKILL"), 2000);
      await child.exited.finally(() => clearTimeout(kill));
    }
    await this.starting?.catch(() => {});
    if (this.state !== "template") this.state = "idle";
  }
  async reconfigure(modelPath: string) {
    await this.stop();
    this.config = { ...this.config, NARRATOR_MODEL_PATH: modelPath };
    this.state = "idle"; this.error = undefined; this.modelHash = "unavailable"; this.crashes = 0;
  }
  async close() { this.closed = true; await this.stop(); }
}
