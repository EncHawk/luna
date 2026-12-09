import { readdir } from "node:fs/promises";
import { resolve, basename } from "node:path";
import { z } from "zod";
import { loadConfig, type Config } from "../server/config";
import { UciProcess } from "../server/engine/uci-process";
import { openDatabase } from "../server/db";

const startFen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";

async function binaryVersion(path: string): Promise<string> {
  const child = Bun.spawn([path, "--version"], { stdout: "pipe", stderr: "pipe" });
  const timer = setTimeout(() => child.kill("SIGKILL"), 5000);
  try {
    const [stdout, stderr, code] = await Promise.all([new Response(child.stdout).text(), new Response(child.stderr).text(), child.exited]);
    if (code !== 0) throw new Error(`${path} --version exited ${code}`);
    const version = (stdout || stderr).trim().split("\n")[0];
    if (!version) throw new Error(`${path} did not report a version`);
    return version;
  } finally { clearTimeout(timer); }
}

const manifestSchema = z.array(z.object({
  name: z.string(), file: z.string(), sha256: z.string().regex(/^[a-fA-F0-9]{64}$/),
  sizeBytes: z.number().int().positive(), quantization: z.string(), license: z.string(),
  minLlamaCpp: z.string(), promptVersion: z.string(),
}));
async function checkModel(config: Config): Promise<string> {
  const file = Bun.file(config.NARRATOR_MODEL_PATH);
  if (!await file.exists()) throw new Error(`Missing model: ${config.NARRATOR_MODEL_PATH} (select/install a GGUF in M4)`);
  const manifest = manifestSchema.parse(await Bun.file(new URL("../models/manifest.json", import.meta.url)).json());
  const entry = manifest.find(e => resolve("models", e.file) === resolve(config.NARRATOR_MODEL_PATH));
  if (!entry) throw new Error(`No manifest entry for ${config.NARRATOR_MODEL_PATH}; cannot verify hash`);
  if (file.size !== entry.sizeBytes) throw new Error(`Model size mismatch for ${entry.file}`);
  const hasher = new Bun.CryptoHasher("sha256");
  for await (const chunk of file.stream()) hasher.update(chunk);
  if (hasher.digest("hex") !== entry.sha256.toLowerCase()) throw new Error(`Model SHA-256 mismatch for ${entry.file}`);
  return `${basename(entry.file)}: size and SHA-256 match`;
}

export async function doctor(): Promise<number> {
  console.log("Talking Stockfish doctor (M0)");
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
  try { config = loadConfig(); console.log("[OK] Configuration: environment validated; host 127.0.0.1"); }
  catch (error) { console.log(`[FAIL] Configuration: ${String(error)}`); return 1; }
  await check("Stockfish", async () => {
    const engine = new UciProcess(config.STOCKFISH_PATH, { threads: config.ENGINE_THREADS, hashMb: config.ENGINE_HASH_MB, timeoutMs: config.ENGINE_TIMEOUT_MS });
    try {
      await engine.start();
      if (!engine.version || Number(engine.version.split(".")[0]) < 16) throw new Error(`Stockfish 16+ required; received ${engine.name}`);
      if (!engine.optionNames.has("UCI_ShowWDL")) throw new Error("UCI_ShowWDL option is not supported");
      let wdl = false;
      await engine.search(startFen, { depth: 4, multipv: 1 }, info => { if (info.wdl) wdl = true; });
      if (!wdl) throw new Error("Engine did not emit WDL in a depth-4 search");
      return `${engine.name}; UCI ready; WDL supported`;
    } finally { await engine.kill(); }
  });
  if (config.NARRATOR_MODE === "template") {
    console.log("[SKIP] Narrator: template mode; llama-server and model file are not required");
  } else {
    await check("llama-server", async () => `${await binaryVersion(config.LLAMA_SERVER_PATH)} (minimum supported build will be pinned in M4)`);
    await check("Narrator model", () => checkModel(config));
  }
  if (!config.LC0_PATH && !config.MAIA_WEIGHTS_DIR) {
    console.log("[SKIP] Maia: optional; LC0_PATH and MAIA_WEIGHTS_DIR are unset");
  } else {
    await check("Maia", async () => {
      if (!config.LC0_PATH || !config.MAIA_WEIGHTS_DIR) throw new Error("Set both LC0_PATH and MAIA_WEIGHTS_DIR");
      const version = await binaryVersion(config.LC0_PATH);
      const files = await readdir(config.MAIA_WEIGHTS_DIR, { withFileTypes: true });
      if (!files.some(f => f.isFile() && /\.(pb(?:\.gz)?|nnue)$/.test(f.name))) throw new Error(`No Maia weight files in ${config.MAIA_WEIGHTS_DIR}`);
      return `${version}; weights found (policy integration is M7)`;
    });
  }
  await check("Database", () => {
    const db = openDatabase(config.DB_PATH);
    db.close();
    return `${config.DB_PATH}: SQLite write and rollback succeeded`;
  });
  console.log(failures ? `Doctor failed: ${failures} required check(s) failed.` : "Doctor passed: all required checks are green.");
  return failures ? 1 : 0;
}
if (import.meta.main) process.exitCode = await doctor();
