import { mkdir, open, rename, rm, stat } from "node:fs/promises";
import { resolve } from "node:path";
import { checkModelFile, modelEntrySchema, readManifest, type ModelEntry } from "../server/narrator/models";

// This is the only narrator path allowed to access the network beyond loopback.
export async function fetchModel(input: ModelEntry, directory: string, options: { signal?: AbortSignal; fetch?: (input: string | URL | Request, init?: RequestInit) => Promise<Response> } = {}) {
  options.signal?.throwIfAborted();
  const entry = modelEntrySchema.parse(input), destination = resolve(directory, entry.file), partial = `${destination}.part`;
  await mkdir(directory, { recursive: true });
  if (await Bun.file(destination).exists()) { await checkModelFile(entry, destination); return destination; }
  let offset = await stat(partial).then(s => s.size, () => 0);
  if (offset > entry.sizeBytes) { await rm(partial); offset = 0; }
  if (offset < entry.sizeBytes) {
    const response = await (options.fetch ?? fetch)(entry.url, { headers: offset ? { Range: `bytes=${offset}-` } : {}, ...(options.signal ? { signal: options.signal } : {}) });
    if (!response.ok || !response.body) throw new Error(`Model download HTTP ${response.status}`);
    if (response.status === 206) {
      const range = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(response.headers.get("Content-Range") ?? "");
      if (!range || Number(range[1]) !== offset || Number(range[2]) !== entry.sizeBytes - 1 || Number(range[3]) !== entry.sizeBytes) { await response.body.cancel(); throw new Error("Invalid download Content-Range"); }
    } else if (response.status === 200) offset = 0; // Server ignored Range: safely restart.
    else { await response.body.cancel(); throw new Error("Unexpected download status"); }
    const file = await open(partial, offset ? "a" : "w");
    try {
      for await (const chunk of response.body) {
        options.signal?.throwIfAborted();
        if (offset + chunk.byteLength > entry.sizeBytes) throw new Error("Download exceeds pinned model size");
        await file.writeFile(chunk); offset += chunk.byteLength;
      }
      await file.sync();
    } finally { await file.close(); }
  }
  if (offset !== entry.sizeBytes) throw new Error(`Incomplete download: ${offset}/${entry.sizeBytes}; rerun to resume`);
  try { await checkModelFile(entry, partial); }
  catch (error) { await rm(partial, { force: true }); throw error; }
  await rename(partial, destination); return destination;
}
if (import.meta.main) {
  try {
    const entries = await readManifest(), args = process.argv.slice(2), name = args[args.indexOf("--model") + 1];
    if (!args.includes("--model") || !args.includes("--accept-license")) {
      console.log(entries.map(e => `${e.name}: ${e.file}, ${e.sizeBytes} bytes, ${e.license}`).join("\n"));
      console.log("No download performed. After approval and licence review: bun run models:fetch --model <name> --accept-license");
    } else {
      const entry = entries.find(e => e.name === name || e.file === name);
      if (!entry) throw new Error("Unknown model; run models:fetch to list pinned candidates");
      console.log(await fetchModel(entry, resolve("models")));
    }
  } catch (error) { console.error(String(error)); process.exitCode = 1; }
}
