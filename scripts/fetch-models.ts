import { resolve } from "node:path";
import { checkModelFile, modelEntrySchema, readManifest, type ModelEntry } from "../server/narrator/models";
import { downloadModel } from "../server/narrator/download";

// CLI and Settings share the same bounded, resumable, hash-checked transfer.
export async function fetchModel(input: ModelEntry, directory: string, options: { signal?: AbortSignal; fetch?: (input: string | URL | Request, init?: RequestInit) => Promise<Response> } = {}) {
  options.signal?.throwIfAborted();
  const entry = modelEntrySchema.parse(input), destination = resolve(directory, entry.file);
  if (await Bun.file(destination).exists()) { await checkModelFile(entry, destination); return destination; }
  return (await downloadModel(entry, directory, { ...options, fetch: options.fetch as typeof fetch | undefined })).path;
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
