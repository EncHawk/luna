import { installedOllama } from "../server/narrator/ollama";
import { availableMemory, requireModelMemory } from "../server/narrator/memory";
import type { AvailableMemory } from "../shared/types";
import { SettingsService } from "../server/settings";
import { inspectModel, llamaBuild } from "../server/narrator/models";
import { Maia } from "../server/engine/maia";
import { basename } from "node:path";
import { loadConfig, type Config } from "../server/config";
import { UciProcess } from "../server/engine/uci-process";
import { supportedStockfish } from "../server/engine/uci-parser";
import { openDatabase } from "../server/db";

const startFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

async function binaryVersion(path: string): Promise<string> {
  const child = Bun.spawn([path, "--version"], { stdout: "pipe", stderr: "pipe" });
  const timer = setTimeout(() => child.kill("SIGKILL"), 15000);
  try {
    const [stdout, stderr, code] = await Promise.all([new Response(child.stdout).text(), new Response(child.stderr).text(), child.exited]);
    if (code !== 0) throw new Error(`${path} --version exited ${code}`);
    const lines = (stdout + "\n" + stderr).trim().split("\n");
    const version = lines.find(line => /^version:/i.test(line.trim())) ?? lines[0];
    if (!version) throw new Error(`${path} did not report a version`);
    return version;
  } finally { clearTimeout(timer); }
}

async function checkModel(config: Config, memory: AvailableMemory, inspect = inspectModel): Promise<string> {
  const file = Bun.file(config.NARRATOR_MODEL_PATH);
  if (!await file.exists()) throw new Error(`Missing model: ${config.NARRATOR_MODEL_PATH}; install or import one in Settings > Narrator models`);
  requireModelMemory(file.size, memory);
  const model = await inspect(config.NARRATOR_MODEL_PATH);
  const version = await binaryVersion(config.LLAMA_SERVER_PATH);
  if (model.minLlamaCpp && llamaBuild(version) < Number(model.minLlamaCpp.slice(1))) throw new Error(`Model requires ${model.minLlamaCpp} or newer`);
  return `${basename(config.NARRATOR_MODEL_PATH)}: SHA-256 ${model.hash}; ${model.architecture}; ${model.minLlamaCpp ? `minimum ${model.minLlamaCpp}` : "architecture build floor unknown; loader checks compatibility"}. Install/import/choose models in Settings; doctor never downloads.`;
}

export async function doctor(): Promise<number> {
  console.log("Talking Stockfish doctor");
  let failures = 0;
  const check = async (name: string, action: () => string | Promise<string>) => {
    try { console.log(`[OK] ${name}: ${await action()}`); }
    catch (error) { failures++; console.log(`[FAIL] ${name}: ${error instanceof Error ? error.message : String(error)}`); }
  };
  await check("Bun", () => {
    if (!/^1\./.test(Bun.version) || Bun.semver.satisfies(Bun.version, "<1.3.3")) throw new Error("Bun 1.3.3 or newer in the 1.x series is required");
    return Bun.version;
  });
  let config: Config;
  let inspect = inspectModel;
  try { config = loadConfig(); console.log("[OK] Configuration: environment validated; host 127.0.0.1"); }
  catch (error) { console.log(`[FAIL] Configuration: ${String(error)}`); return 1; }
  await check("Database", () => {
    const db = openDatabase(config.DB_PATH);
    try { const preferences = new SettingsService(db, config); config = { ...config, NARRATOR_MODE: preferences.get().narratorMode, NARRATOR_PROVIDER: preferences.get().narratorProvider, NARRATOR_MODEL_PATH: preferences.modelPath() }; inspect = path => preferences.library.inspect(path); }
    finally { db.close(); }
    return `${config.DB_PATH}: SQLite write and rollback succeeded; saved narrator preferences applied`;
  });
  await check("Stockfish", async () => {
    const engine = new UciProcess(config.STOCKFISH_PATH, { threads: config.ENGINE_THREADS, hashMb: config.ENGINE_HASH_MB, timeoutMs: config.ENGINE_TIMEOUT_MS });
    try {
      await engine.start();
      if (!supportedStockfish(engine.version)) throw new Error(`Stockfish 16+ required; received ${engine.name}`);
      if (!engine.optionNames.has("UCI_ShowWDL")) throw new Error("UCI_ShowWDL option is not supported");
      let wdl = false;
      await engine.search(startFen, { depth: 4, multipv: 1 }, info => { if (info.wdl) wdl = true; });
      if (!wdl) throw new Error("Engine did not emit WDL in a depth-4 search");
      return `${engine.name}; UCI ready; WDL supported`;
    } finally { await engine.kill(); }
  });
  const memory = availableMemory();
  console.log(`[INFO] Available RAM: ${memory.availableBytes ?? "unknown"} bytes via ${memory.method}${memory.method === "vm_stat" ? " (free + inactive + speculative + purgeable pages)" : ""}`);
  if (config.NARRATOR_MODE === "template") {
    console.log("[SKIP] Narrator: template mode; llama-server and model file are not required");
  } else if (config.NARRATOR_PROVIDER !== "llama" && (await installedOllama()).available) {
    console.log("[OK] Narrator: existing local Ollama gemma4:e2b is available; read-only discovery, no generation/download performed");
  } else {
    await check("llama-server", async () => `${await binaryVersion(config.LLAMA_SERVER_PATH)} (transport baseline b8110; see candidate compatibility notes)`);
    await check("Narrator model", () => checkModel(config, memory, inspect));
  }
  if (!config.LC0_PATH && !config.MAIA_WEIGHTS_DIR) {
    console.log("[SKIP] Maia: optional; LC0_PATH and MAIA_WEIGHTS_DIR are unset");
  } else {
    await check("Maia", async () => {
      if (!config.LC0_PATH || !config.MAIA_WEIGHTS_DIR) throw new Error("Set both LC0_PATH and MAIA_WEIGHTS_DIR");
      const maia = new Maia(config);
      try {
        await maia.start();
        if (!maia.health.available) throw new Error(maia.health.error ?? "lc0 unavailable");
        for (const rating of maia.health.ratings) await maia.policy(startFen, rating);
        return `${maia.engineName}; VerboseMoveStats and complete go-nodes-1 policy checked for ${maia.health.ratings.join(", ")}`;
      } finally { await maia.close(); }
    });
  }
  console.log(failures ? `Doctor failed: ${failures} required check(s) failed.` : "Doctor passed: all required checks are green.");
  return failures ? 1 : 0;
}
if (import.meta.main) process.exitCode = await doctor();
