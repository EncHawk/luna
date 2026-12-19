#!/usr/bin/env bun
/**
 * Trains the Insights model on Kaggle (GPU T4) through the Kaggle API. Nothing trains locally.
 *
 *   bun training/kaggle.ts run              # upload dataset -> push kernel on T4 -> wait -> download -> score
 *   bun training/kaggle.ts upload           # dataset/ -> private Kaggle Dataset <user>/luna-insights
 *   bun training/kaggle.ts push             # finetune/kaggle_gemma4_insights.py -> kernel <user>/luna-insights-e4b
 *   bun training/kaggle.ts status | wait    # poll the kernel
 *   bun training/kaggle.ts output           # download /kaggle/working into training/runs/<stamp>/ and score it
 *   bun training/kaggle.ts export --adapter training/runs/<run>/luna-output
 *                                           # CPU only (no GPU hours): upload a trained adapter, merge it, build the GGUF
 *   bun training/kaggle.ts quota            # weekly Kaggle GPU hours used / left and when they refresh
 *   bun training/kaggle.ts dashboard        # live loss/epoch dashboard at http://127.0.0.1:8787 (refreshes every 10 s)
 *
 * Recipes: --recipe insights (default; Gemma 4 E4B Insights SFT) or --recipe bridge (Leela -> SmolLM3
 * cross-attention bridge, arXiv:2610.03695v1 domain adaptation; dataset from finetune/bridge/generate.ts).
 *
 * Flags: --dataset <dir> (default dataset, or dataset/bridge for the bridge), --accelerator <name> (default NvidiaTeslaT4),
 *        --timeout <seconds>, --dry-run (stage files and print metadata, no API calls), --port <n> (dashboard),
 *        --adapter <dir> (export: a downloaded luna-output/ holding adapter/ and generations.jsonl),
 *        --resume (bridge push: attach this kernel's last completed output and continue after its finished stages).
 *
 * Credentials: KAGGLE_API_TOKEN from luna/.env, passed only to the Kaggle CLI's environment.
 * The CLI runs through `uvx` (ephemeral, pinned), so nothing is installed into the project or system Python.
 */
import { cp, mkdir, rm, readdir } from "node:fs/promises";
import { existsSync } from "node:fs";
import { resolve, join } from "node:path";
import { parseArgs } from "node:util";

const ROOT = resolve(import.meta.dir, "..");
const STAGING = join(ROOT, "training", ".staging");
const RUNS = join(ROOT, "training", "runs");
interface Recipe {
  script: string; datasetSlug: string; kernelSlug: string; title: string; subtitle: string; defaultDataset: string;
  schema: string; files: string[]; modelSources: string[];
}
const RECIPES: Record<string, Recipe> = {
  insights: {
    script: "kaggle_gemma4_insights.py", datasetSlug: "luna-insights", kernelSlug: "luna-insights-e4b", title: "Luna Insights E4B",
    subtitle: "Engine-grounded chess coaching paragraphs for Gemma 4 E4B SFT", defaultDataset: "dataset", schema: "luna.insights.v1",
    files: ["train.jsonl", "val.jsonl", "test.jsonl", "manifest.json", "template-parity.json"],
    modelSources: ["google/gemma-4/transformers/gemma-4-e4b-it/1"], // Apache 2.0, mounted read-only
  },
  bridge: {
    script: "kaggle_bridge_pawn.py", datasetSlug: "luna-bridge-qa", kernelSlug: "luna-bridge-pawn", title: "Luna Bridge Pawn",
    subtitle: "Leela-to-LM domain adaptation QA (arXiv 2610.03695 replication)", defaultDataset: "dataset/bridge", schema: "luna.bridge.v1",
    files: ["manifest.json", ...[1, 2, 3, 4].flatMap(n => ["train", "val", "test"].map(s => `stage${n}-${s}.jsonl`))],
    modelSources: [], // SmolLM3-3B and the Leela weights come from Hugging Face inside the kernel
  },
};
const KAGGLE_CLI = ["uvx", "-q", "--python", "3.12", "--with", "six", "kaggle==2.2.5"];
const POLL_MS = 60_000;

const { values: flags, positionals } = parseArgs({
  args: Bun.argv.slice(2), allowPositionals: true,
  options: {
    dataset: { type: "string" },
    accelerator: { type: "string", default: "NvidiaTeslaT4" },
    timeout: { type: "string" },
    "dry-run": { type: "boolean", default: false },
    recipe: { type: "string", default: "insights" },
    port: { type: "string", default: "8787" },
    adapter: { type: "string" },
    resume: { type: "boolean", default: false },
  },
});
const command = positionals[0] ?? "help";
const chosen = RECIPES[flags.recipe!];
if (!chosen) throw new Error(`Unknown recipe ${flags.recipe}; use ${Object.keys(RECIPES).join(" or ")}`);
const recipe: Recipe = chosen;
const SCRIPT = join(ROOT, "finetune", recipe.script);
const DATASET_SLUG = recipe.datasetSlug;
const KERNEL_SLUG = recipe.kernelSlug;
const EXPORT_SLUG = "luna-insights-e4b-export";
// Kaggle only attaches the output of a kernel run that completed, so export uploads the adapter as a dataset.
const ADAPTER_SLUG = "luna-insights-adapter";
const ADAPTER_RESULTS = ["generations.jsonl", "eval-metrics.json", "test-selection.json", "checkpoints.json"];
const DATASET_FILES = recipe.files;
const datasetDir = resolve(ROOT, flags.dataset ?? recipe.defaultDataset);
const dryRun = flags["dry-run"]!;

/** Reads only KAGGLE_API_TOKEN from luna/.env; the value is never printed. */
async function kaggleEnv(): Promise<Record<string, string>> {
  const env: Record<string, string> = { ...process.env as Record<string, string> };
  const file = Bun.file(join(ROOT, ".env"));
  if (await file.exists()) {
    for (const line of (await file.text()).split("\n")) {
      const m = line.match(/^\s*KAGGLE_API_TOKEN\s*=\s*(.*)\s*$/);
      if (m) env.KAGGLE_API_TOKEN = m[1]!.replace(/^["']|["']$/g, "");
    }
  }
  if (!env.KAGGLE_API_TOKEN) throw new Error("KAGGLE_API_TOKEN is missing from luna/.env");
  env.PYTHONUNBUFFERED = "1"; // stream `kernels logs -f` without pipe buffering
  env.PYTHONIOENCODING = "utf-8"; // tqdm bars are UTF-8
  return env;
}

async function kaggle(args: string[], opts: { quiet?: boolean; allowFail?: boolean } = {}) {
  const proc = Bun.spawn([...KAGGLE_CLI, ...args], { cwd: ROOT, env: await kaggleEnv(), stdout: "pipe", stderr: "pipe" });
  const [out, err, code] = await Promise.all([new Response(proc.stdout).text(), new Response(proc.stderr).text(), proc.exited]);
  const text = (out + err).trim();
  if (code !== 0 && !opts.allowFail) throw new Error(`kaggle ${args.slice(0, 2).join(" ")} failed (exit ${code}):\n${text}`);
  if (!opts.quiet && text) console.log(text);
  return { code, text };
}

async function username(): Promise<string> {
  if (process.env.KAGGLE_USERNAME) return process.env.KAGGLE_USERNAME;
  const { text } = await kaggle(["config", "view"], { quiet: true });
  const name = text.match(/username:\s*(\S+)/)?.[1];
  if (!name || name === "None") throw new Error("Could not resolve the Kaggle username; set KAGGLE_USERNAME");
  return name;
}

async function checkDataset() {
  for (const name of DATASET_FILES) if (!existsSync(join(datasetDir, name))) throw new Error(`${datasetDir} is missing ${name}; run generate.ts assemble first`);
  const manifest = await Bun.file(join(datasetDir, "manifest.json")).json();
  if (manifest.schema !== recipe.schema) throw new Error(`Unexpected manifest schema ${manifest.schema}`);
  for (const name of DATASET_FILES.filter(f => f.endsWith(".jsonl"))) {
    const rows = (await Bun.file(join(datasetDir, name)).text()).split("\n").filter(Boolean).length;
    if (!rows) throw new Error(`${name} is empty`);
  }
  return manifest;
}

async function upload(user: string) {
  const manifest = await checkDataset();
  const dir = join(STAGING, "dataset");
  await rm(dir, { recursive: true, force: true });
  await mkdir(dir, { recursive: true });
  for (const name of DATASET_FILES) await cp(join(datasetDir, name), join(dir, name));
  const id = `${user}/${DATASET_SLUG}`;
  const meta = { title: recipe === RECIPES.insights ? "Luna Insights" : `${recipe.title} QA`, id, licenses: [{ name: "unknown" }], subtitle: recipe.subtitle };
  await Bun.write(join(dir, "dataset-metadata.json"), JSON.stringify(meta, null, 2));
  console.log(`dataset ${id}: ${JSON.stringify(manifest.splits ?? manifest.counts)} (staged in ${dir})`);
  if (dryRun) return id;
  const exists = (await kaggle(["datasets", "status", id], { quiet: true, allowFail: true })).code === 0;
  if (exists) await kaggle(["datasets", "version", "-p", dir, "-m", `${flags.recipe} ${manifest.counts?.accepted ?? ""} ${new Date().toISOString()}`]);
  else await kaggle(["datasets", "create", "-p", dir]); // private unless --public is passed
  for (let i = 0; i < 30; i++) {
    const { code, text } = await kaggle(["datasets", "status", id], { quiet: true, allowFail: true });
    if (code !== 0) { await Bun.sleep(10_000); continue; } // a new dataset briefly answers 403/404
    if (/ready/i.test(text)) { console.log(`dataset ${id} is ready`); return id; }
    if (/error/i.test(text)) throw new Error(`dataset ${id} failed processing: ${text}`);
    await Bun.sleep(10_000);
  }
  throw new Error(`dataset ${id} did not become ready in 5 minutes`);
}

/**
 * Training pushes run on the GPU. An export push runs the same script CPU-only with the adapter
 * dataset attached: the script then finds the trained adapter and skips training and generation.
 */
/** Uploads adapter files plus their run results, flat, as the private dataset <user>/luna-insights-adapter. */
async function uploadAdapter(user: string) {
  if (!flags.adapter) throw new Error("export needs --adapter <dir>, a downloaded luna-output/ with adapter/ and generations.jsonl");
  const source = resolve(ROOT, flags.adapter);
  const adapter = join(source, "adapter");
  for (const need of [join(adapter, "adapter_config.json"), join(adapter, "adapter_model.safetensors"), join(source, "generations.jsonl")]) {
    if (!existsSync(need)) throw new Error(`${need} is missing`);
  }
  const dir = join(STAGING, "adapter");
  await rm(dir, { recursive: true, force: true });
  await mkdir(dir, { recursive: true });
  for (const entry of await readdir(adapter, { withFileTypes: true })) {
    if (entry.isFile()) await cp(join(adapter, entry.name), join(dir, entry.name));
  }
  for (const name of ADAPTER_RESULTS) if (existsSync(join(source, name))) await cp(join(source, name), join(dir, name));
  const id = `${user}/${ADAPTER_SLUG}`;
  await Bun.write(join(dir, "dataset-metadata.json"), JSON.stringify({ title: "Luna Insights Adapter", id,
    licenses: [{ name: "unknown" }], subtitle: "LoRA adapter for Gemma 4 E4B (Apache 2.0 base), export input" }, null, 2));
  console.log(`adapter dataset ${id} from ${source} (staged in ${dir})`);
  if (dryRun) return id;
  const exists = (await kaggle(["datasets", "status", id], { quiet: true, allowFail: true })).code === 0;
  if (exists) await kaggle(["datasets", "version", "-p", dir, "-m", `adapter ${new Date().toISOString()}`]);
  else await kaggle(["datasets", "create", "-p", dir]); // private unless --public is passed
  for (let i = 0; i < 60; i++) {
    const { code, text } = await kaggle(["datasets", "status", id], { quiet: true, allowFail: true });
    if (code !== 0) { await Bun.sleep(10_000); continue; } // a new dataset briefly answers 403/404
    if (/ready/i.test(text)) { console.log(`dataset ${id} is ready`); return id; }
    if (/error/i.test(text)) throw new Error(`dataset ${id} failed processing: ${text}`);
    await Bun.sleep(10_000);
  }
  throw new Error(`dataset ${id} did not become ready in 10 minutes`);
}

async function push(user: string, mode: "train" | "export" = "train") {
  const exporting = mode === "export";
  const dir = join(STAGING, exporting ? "export" : "kernel");
  await rm(dir, { recursive: true, force: true });
  await mkdir(dir, { recursive: true });
  await cp(SCRIPT, join(dir, recipe.script));
  const id = `${user}/${exporting ? EXPORT_SLUG : KERNEL_SLUG}`;
  const meta = {
    id, title: exporting ? "Luna Insights E4B Export" : recipe.title, code_file: recipe.script,
    language: "python", kernel_type: "script", is_private: "true",
    enable_gpu: exporting ? "false" : "true", enable_tpu: "false", enable_internet: "true", machine_shape: "",
    dataset_sources: exporting ? [`${user}/${DATASET_SLUG}`, `${user}/${ADAPTER_SLUG}`] : [`${user}/${DATASET_SLUG}`],
    competition_sources: [], kernel_sources: flags.resume && !exporting ? [id] : [],
    model_sources: recipe.modelSources,
  };
  await Bun.write(join(dir, "kernel-metadata.json"), JSON.stringify(meta, null, 2));
  console.log(`kernel ${id} on ${exporting ? "CPU" : flags.accelerator} (staged in ${dir})`);
  if (dryRun) return id;
  const args = ["kernels", "push", "-p", dir];
  if (!exporting) args.push("--accelerator", flags.accelerator!);
  if (flags.timeout) args.push("-t", flags.timeout);
  await kaggle(args);
  console.log(`https://www.kaggle.com/code/${id}`);
  return id;
}

async function status(id: string) {
  const { text } = await kaggle(["kernels", "status", id], { quiet: true });
  const state = text.match(/status "?([\w.]+)"?/i)?.[1]?.split(".").pop()?.toLowerCase() ?? "unknown";
  return { state, text };
}

async function wait(id: string) {
  const started = Date.now();
  let last = "";
  for (;;) {
    const { state, text } = await status(id);
    if (state !== last) { console.log(`[${Math.round((Date.now() - started) / 60_000)}m] ${text}`); last = state; }
    if (/complete/.test(state)) return;
    if (/error|cancel/.test(state)) throw new Error(`kernel ${id} ended with ${state}; run \`bun training/kaggle.ts output\` for the log`);
    await Bun.sleep(POLL_MS);
  }
}

async function output(id: string) {
  const dir = join(RUNS, new Date().toISOString().replace(/[:.]/g, "-"));
  await mkdir(dir, { recursive: true });
  await kaggle(["kernels", "output", id, "-p", dir, "-o"]);
  if (recipe === RECIPES.bridge) {
    const files = (await readdir(dir, { withFileTypes: true, recursive: true }))
      .filter(e => e.isFile() && /^generations-stage\d.*\.jsonl$/.test(e.name)).map(e => join(e.parentPath, e.name)).sort();
    console.log(`downloaded to ${dir}`);
    if (!files.length) { console.log("no generations-stage*.jsonl in the output (read the .log file)"); return dir; }
    const proc = Bun.spawn(["bun", "finetune/bridge/score.ts", ...files], { cwd: ROOT, stdout: "pipe", stderr: "inherit" });
    const report = await new Response(proc.stdout).text();
    await Bun.write(join(dir, "score.json"), report);
    console.log(report.trim());
    return dir;
  }
  const generations = (await findFile(dir, "generations.jsonl"));
  console.log(`downloaded to ${dir}`);
  if (!generations) { console.log("no generations.jsonl in the output (the run may have failed; read the .log file)"); return dir; }
  const proc = Bun.spawn(["bun", "finetune/insights/evaluate.ts", "--dataset", datasetDir, "--generations", generations], { cwd: ROOT, stdout: "pipe", stderr: "inherit" });
  const report = await new Response(proc.stdout).text();
  await Bun.write(join(dir, "score.json"), report);
  console.log(report.trim());
  return dir;
}

async function findFile(dir: string, name: string): Promise<string | undefined> {
  for (const entry of await readdir(dir, { withFileTypes: true, recursive: true })) {
    if (entry.isFile() && entry.name === name) return join(entry.parentPath, entry.name);
  }
}

type ProgressPoint = { phase: string; elapsed?: number; step?: number; max_steps?: number; epoch?: number;
  epochs?: number; loss?: number; eval_loss?: number; learning_rate?: number; grad_norm?: number; done?: number; of?: number };

type CheckpointPoint = { step: number; epoch?: number; loss?: number | null; elapsed?: number; path?: string; count?: number; max_steps?: number };

/** Parses `kaggle quota` table output into {resource: {used, remaining, total, refreshAt}} (hours). */
export function parseQuota(text: string) {
  const quota: Record<string, { used: number; remaining: number; total: number; refreshAt: string }> = {};
  for (const line of text.split("\n")) {
    const m = line.trim().match(/^(\w+)\s+([\d.]+)h\s+([\d.]+)h\s+([\d.]+)h\s+(\S+)/);
    if (m) quota[m[1]!] = { used: Number(m[2]), remaining: Number(m[3]), total: Number(m[4]), refreshAt: m[5]! };
  }
  return quota;
}

async function quota() {
  const { text } = await kaggle(["quota"], { quiet: true });
  return parseQuota(text);
}

/** Parses the Kaggle log (a JSON list of {stream_name, time, data}) into progress points and a readable tail. */
export function parseKernelLog(raw: string) {
  let events: { stream_name?: string; time?: number; data?: string }[] = [];
  try { events = JSON.parse(raw); } catch { events = [{ data: raw }]; }
  if (!Array.isArray(events)) events = [];
  const lines: string[] = [];
  let runSeconds = 0;
  for (const event of events) {
    runSeconds = Math.max(runSeconds, event.time ?? 0);
    for (const line of (event.data ?? "").split("\n")) {
      const shown = line.split("\r").filter(part => part.trim()).pop()?.trimEnd(); // last tqdm frame only
      if (shown) lines.push(shown);
    }
  }
  const points: ProgressPoint[] = [];
  const legacy: ProgressPoint[] = [];
  const checkpoints: CheckpointPoint[] = [];
  for (const line of lines) {
    const saved = line.indexOf("LUNA_CHECKPOINT ");
    if (saved >= 0) {
      try { checkpoints.push(JSON.parse(line.slice(saved + 16))); } catch { /* partial line */ }
      continue;
    }
    const marker = line.indexOf("LUNA_PROGRESS ");
    if (marker >= 0) {
      try { points.push(JSON.parse(line.slice(marker + 14))); } catch { /* partial line */ }
    } else if (/^\{'(loss|eval_loss)'/.test(line.trim())) {
      // Trainer's own log dict, for runs started before the progress callback existed.
      try {
        const dict = JSON.parse(line.trim().replace(/'/g, '"'));
        const point: ProgressPoint = { phase: "train" };
        for (const [k, v] of Object.entries(dict)) if (Number.isFinite(Number(v))) (point as any)[k] = Number(v);
        legacy.push(point);
      } catch { /* not a plain dict */ }
    }
  }
  const progress = points.length ? points : legacy;
  const traceback = lines.findLastIndex(l => l.includes("Traceback (most recent call last):"));
  const error = traceback >= 0 ? lines.slice(traceback, traceback + 40).filter(l => !/SyntaxWarning|NbConvertApp|cells\[i\]|text = re\.sub/.test(l)).join("\n") : null;
  const tail = lines.filter(l => !l.startsWith("LUNA_PROGRESS ") && !l.startsWith("LUNA_CHECKPOINT ") && !/^Log stream connection lost/.test(l)).slice(-40);
  // Bridge runs print "stage1: exact-text 312/350" after each stage's test and "stage1-final: ..." at the end.
  const tests: Record<string, { pass: number; total: number }> = {};
  for (const line of lines) {
    const m = line.match(/(stage\d+(?:-final)?): exact-text (\d+)\/(\d+)/);
    if (m) tests[m[1]!] = { pass: Number(m[2]), total: Number(m[3]) };
  }
  return { runSeconds: Math.round(runSeconds), progress, checkpoints, error, tail, tests };
}

async function dashboard(user: string) {
  const id = `${user}/${KERNEL_SLUG}`;
  const page = join(ROOT, "training", "dashboard.html");
  const REFRESH_MS = 10_000;
  const title = recipe === RECIPES.insights ? "Luna Insights · Gemma 4 E4B on Kaggle T4" : "Luna Bridge · Leela BT5 → SmolLM3-3B on Kaggle T4 ×2 (arXiv:2610.03695)";
  const manifestFile = Bun.file(join(datasetDir, "manifest.json"));
  const manifest = await manifestFile.exists() ? await manifestFile.json() : null;
  let snapshot: Record<string, unknown> = { kernel: id, title, state: "loading", fetchedAt: null };
  let inFlight: Promise<void> | null = null;
  let fetchedAt = 0;
  const QUOTA_MS = 5 * 60_000; // quota moves slowly; don't ask Kaggle every refresh
  let quotaInfo: { gpu?: ReturnType<typeof parseQuota>[string]; fetchedAt?: string } = {};
  let quotaAt = 0;

  // `kernels logs` is empty while a kernel runs; `kernels logs -f` streams it live (replaying from the
  // start), so keep one follower open during a run and restart it if the stream drops.
  let follower: ReturnType<typeof Bun.spawn> | null = null;
  let followText = "";
  let shownText = "";
  let followDataAt = 0;
  // The Kaggle CLI's own reconnect after "Log stream connection lost, reconnecting..." can hang for good,
  // leaving the dashboard frozen. Restart a follower that has gone quiet: after a dropped connection
  // quickly, otherwise only after a long silence (a stage-end test prints nothing for ~10 minutes).
  const DROPPED_MS = 45_000, SILENT_MS = 5 * 60_000;
  const stalled = () => {
    const quiet = Date.now() - followDataAt;
    const dropped = /connection lost, reconnecting\.*\s*$/i.test(followText.slice(-300));
    return quiet > (dropped ? DROPPED_MS : SILENT_MS);
  };
  const follow = async () => {
    if (follower && stalled()) { console.log("log stream stalled; restarting it"); stopFollowing(); }
    if (follower) return;
    followText = "";
    followDataAt = Date.now();
    const proc = Bun.spawn([...KAGGLE_CLI, "kernels", "logs", "-f", id], { cwd: ROOT, env: await kaggleEnv(), stdout: "pipe", stderr: "pipe" });
    follower = proc;
    const pump = async (stream: ReadableStream<Uint8Array>) => {
      const decoder = new TextDecoder();
      for await (const chunk of stream) { followText += decoder.decode(chunk, { stream: true }); followDataAt = Date.now(); }
    };
    void pump(proc.stdout as ReadableStream<Uint8Array>);
    void pump(proc.stderr as ReadableStream<Uint8Array>);
    void proc.exited.then(() => { if (follower === proc) follower = null; });
  };
  // uvx starts the Kaggle CLI as a child process: stop both, or the old stream keeps running.
  const stopFollowing = () => {
    if (follower) { Bun.spawnSync(["pkill", "-P", String(follower.pid)]); follower.kill(); }
    follower = null;
  };
  for (const signal of ["SIGINT", "SIGTERM"] as const) process.on(signal, () => { stopFollowing(); process.exit(0); });

  const refresh = () => inFlight ??= (async () => {
    try {
      const st = await status(id).catch(e => ({ state: "unknown", text: String(e.message ?? e) }));
      let text = "";
      let logError: string | null = null;
      if (/running|queued|unknown/.test(st.state)) {
        await follow();
        text = followText;
      } else {
        stopFollowing();
        const logs = await kaggle(["kernels", "logs", id], { quiet: true, allowFail: true });
        if (logs.code === 0 && logs.text.length > 2) text = logs.text;
        else { text = followText; logError = logs.code === 0 ? null : logs.text.slice(-500); }
      }
      // A restarted follower replays from the start: keep the longer view until it catches up.
      if (text.length >= shownText.length || !/running|queued/.test(st.state)) shownText = text;
      if (Date.now() - quotaAt > QUOTA_MS) {
        quotaAt = Date.now();
        const q = await quota().catch(() => null);
        if (q?.GPU) quotaInfo = { gpu: q.GPU, fetchedAt: new Date().toISOString() };
      }
      snapshot = { kernel: id, title, recipe: flags.recipe, manifest: manifest ? { counts: manifest.counts } : null, url: `https://www.kaggle.com/code/${id}`, state: st.state, statusText: st.text,
        fetchedAt: new Date().toISOString(), refreshMs: REFRESH_MS, live: !!follower, logError, quota: quotaInfo,
        ...parseKernelLog(shownText || "[]") };
    } finally { fetchedAt = Date.now(); inFlight = null; }
  })();
  const server = Bun.serve({
    hostname: "127.0.0.1", port: Number(flags.port), idleTimeout: 120, // the first Kaggle refresh can take longer than 10 s
    async fetch(req) {
      const path = new URL(req.url).pathname;
      if (path === "/api/progress") {
        if (Date.now() - fetchedAt > REFRESH_MS) await refresh();
        return Response.json(snapshot, { headers: { "cache-control": "no-store" } });
      }
      if (path === "/" || path === "/dashboard.html") return new Response(Bun.file(page), { headers: { "content-type": "text/html; charset=utf-8" } });
      return new Response("not found", { status: 404 });
    },
  });
  console.log(`dashboard for ${id}: http://${server.hostname}:${server.port}  (Ctrl+C to stop)`);
  await refresh();
  setInterval(() => { if (Date.now() - fetchedAt > REFRESH_MS) void refresh(); }, REFRESH_MS); // keep the stream warm
  await new Promise(() => {}); // serve until interrupted
}

const HELP = (await Bun.file(import.meta.path).text()).match(/\/\*\*([\s\S]*?)\*\//)![1]!.replace(/^ \* ?/gm, "");

async function main() {
  if (command === "help") return console.log(HELP.trim());
  const user = dryRun ? (process.env.KAGGLE_USERNAME ?? "<user>") : await username();
  const kernel = `${user}/${KERNEL_SLUG}`;
  switch (command) {
    case "upload": await upload(user); break;
    case "push": await push(user); break;
    case "status": console.log((await status(kernel)).text); break;
    case "quota": {
      const gpu = (await quota()).GPU;
      if (!gpu) throw new Error("Kaggle returned no GPU quota");
      console.log(`GPU: ${gpu.used}h used, ${gpu.remaining}h of ${gpu.total}h left, refreshes ${new Date(gpu.refreshAt).toString()}`);
      break;
    }
    case "wait": await wait(kernel); break;
    case "output": await output(kernel); break;
    case "dashboard": await dashboard(user); break;
    case "export": {
      await uploadAdapter(user);
      const exportKernel = await push(user, "export");
      if (dryRun) break;
      await wait(exportKernel);
      await output(exportKernel);
      break;
    }
    case "run":
      await upload(user);
      await push(user);
      if (dryRun) break;
      await wait(kernel);
      await output(kernel);
      break;
    default: throw new Error(`Unknown command ${command}; try \`bun training/kaggle.ts help\``);
  }
}

if (import.meta.main) await main();
