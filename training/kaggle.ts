#!/usr/bin/env bun
/**
 * Trains the Insights model on Kaggle (GPU T4) through the Kaggle API. Nothing trains locally.
 *
 *   bun training/kaggle.ts run              # upload dataset -> push kernel on T4 -> wait -> download -> score
 *   bun training/kaggle.ts upload           # dataset/ -> private Kaggle Dataset <user>/luna-insights
 *   bun training/kaggle.ts push             # finetune/kaggle_gemma4_insights.py -> kernel <user>/luna-insights-e4b
 *   bun training/kaggle.ts status | wait    # poll the kernel
 *   bun training/kaggle.ts output           # download /kaggle/working into training/runs/<stamp>/ and score it
 *
 * Flags: --dataset <dir> (default dataset), --accelerator <name> (default NvidiaTeslaT4),
 *        --timeout <seconds>, --dry-run (stage files and print metadata, no API calls).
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
const SCRIPT = join(ROOT, "finetune", "kaggle_gemma4_insights.py");
const DATASET_SLUG = "luna-insights";
const KERNEL_SLUG = "luna-insights-e4b";
const MODEL_SOURCE = "google/gemma-4/transformers/gemma-4-e4b-it/1"; // Apache 2.0, mounted read-only
const DATASET_FILES = ["train.jsonl", "val.jsonl", "test.jsonl", "manifest.json", "template-parity.json"];
const KAGGLE_CLI = ["uvx", "-q", "--python", "3.12", "--with", "six", "kaggle==2.2.5"];
const POLL_MS = 60_000;

const { values: flags, positionals } = parseArgs({
  args: Bun.argv.slice(2), allowPositionals: true,
  options: {
    dataset: { type: "string", default: "dataset" },
    accelerator: { type: "string", default: "NvidiaTeslaT4" },
    timeout: { type: "string" },
    "dry-run": { type: "boolean", default: false },
  },
});
const command = positionals[0] ?? "help";
const datasetDir = resolve(ROOT, flags.dataset!);
const dryRun = flags["dry-run"]!;

/** Reads only KAGGLE_API_TOKEN from luna/.env; the value is never printed. */
async function kaggleEnv(): Promise<Record<string, string>> {
  const env: Record<string, string> = { ...process.env as Record<string, string> };
  const file = Bun.file(join(ROOT, ".env"));
  if (await file.exists()) {
    for (const line of (await file.text()).split("\n")) {
      const m = line.match(/^\s*KAGGLE_API_TOKEN\s*=\s*(.*)\s*$/);
      if (m) env.KAGGLE_API_TOKEN = m[1].replace(/^["']|["']$/g, "");
    }
  }
  if (!env.KAGGLE_API_TOKEN) throw new Error("KAGGLE_API_TOKEN is missing from luna/.env");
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
  if (manifest.schema !== "luna.insights.v1") throw new Error(`Unexpected manifest schema ${manifest.schema}`);
  for (const split of ["train", "val", "test"]) {
    const rows = (await Bun.file(join(datasetDir, `${split}.jsonl`)).text()).split("\n").filter(Boolean).length;
    if (!rows) throw new Error(`${split}.jsonl is empty`);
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
  const meta = { title: "Luna Insights", id, licenses: [{ name: "unknown" }],
    subtitle: "Engine-grounded chess coaching paragraphs for Gemma 4 E4B SFT" };
  await Bun.write(join(dir, "dataset-metadata.json"), JSON.stringify(meta, null, 2));
  console.log(`dataset ${id}: ${JSON.stringify(manifest.splits)} (staged in ${dir})`);
  if (dryRun) return id;
  const exists = (await kaggle(["datasets", "status", id], { quiet: true, allowFail: true })).code === 0;
  if (exists) await kaggle(["datasets", "version", "-p", dir, "-m", `insights ${manifest.counts?.accepted ?? "?"} rows ${new Date().toISOString()}`]);
  else await kaggle(["datasets", "create", "-p", dir]); // private unless --public is passed
  for (let i = 0; i < 30; i++) {
    const { text } = await kaggle(["datasets", "status", id], { quiet: true, allowFail: true });
    if (/ready/i.test(text)) { console.log(`dataset ${id} is ready`); return id; }
    if (/error/i.test(text)) throw new Error(`dataset ${id} failed processing: ${text}`);
    await Bun.sleep(10_000);
  }
  throw new Error(`dataset ${id} did not become ready in 5 minutes`);
}

async function push(user: string) {
  const dir = join(STAGING, "kernel");
  await rm(dir, { recursive: true, force: true });
  await mkdir(dir, { recursive: true });
  await cp(SCRIPT, join(dir, "kaggle_gemma4_insights.py"));
  const id = `${user}/${KERNEL_SLUG}`;
  const meta = {
    id, title: "Luna Insights E4B", code_file: "kaggle_gemma4_insights.py",
    language: "python", kernel_type: "script", is_private: "true",
    enable_gpu: "true", enable_tpu: "false", enable_internet: "true", machine_shape: "",
    dataset_sources: [`${user}/${DATASET_SLUG}`], competition_sources: [], kernel_sources: [],
    model_sources: [MODEL_SOURCE],
  };
  await Bun.write(join(dir, "kernel-metadata.json"), JSON.stringify(meta, null, 2));
  console.log(`kernel ${id} on ${flags.accelerator} (staged in ${dir})`);
  if (dryRun) return id;
  const args = ["kernels", "push", "-p", dir, "--accelerator", flags.accelerator!];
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

const HELP = (await Bun.file(import.meta.path).text()).match(/\/\*\*([\s\S]*?)\*\//)![1].replace(/^ \* ?/gm, "");

async function main() {
  if (command === "help") return console.log(HELP.trim());
  const user = dryRun ? (process.env.KAGGLE_USERNAME ?? "<user>") : await username();
  const kernel = `${user}/${KERNEL_SLUG}`;
  switch (command) {
    case "upload": await upload(user); break;
    case "push": await push(user); break;
    case "status": console.log((await status(kernel)).text); break;
    case "wait": await wait(kernel); break;
    case "output": await output(kernel); break;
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

await main();
