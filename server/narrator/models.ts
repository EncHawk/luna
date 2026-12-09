import { z } from "zod";
import { resolve } from "node:path";
export const modelEntrySchema = z.object({
  name: z.string().min(1), file: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]*\.gguf$/),
  sha256: z.string().regex(/^[a-f0-9]{64}$/), sizeBytes: z.number().int().positive(),
  quantization: z.string(), license: z.string().min(1), minLlamaCpp: z.string().regex(/^b\d+$/),
  promptVersion: z.literal("narrator.v1"), url: z.url().refine(s => new URL(s).protocol === "https:" && new URL(s).hostname === "huggingface.co" && /\/resolve\/[a-f0-9]{40}\//.test(new URL(s).pathname), "Use a pinned Hugging Face commit URL"),
});
export const manifestSchema = z.array(modelEntrySchema);
export type ModelEntry = z.infer<typeof modelEntrySchema>;
export async function readManifest() { return manifestSchema.parse(await Bun.file(new URL("../../models/manifest.json", import.meta.url)).json()); }
export async function checkModelFile(entry: ModelEntry, path = resolve("models", entry.file)): Promise<string> {
  const file = Bun.file(path);
  if (!await file.exists()) throw new Error(`Missing model: ${path}; approve and fetch a candidate first`);
  if (file.size !== entry.sizeBytes) throw new Error(`Model size mismatch for ${entry.file}`);
  const hasher = new Bun.CryptoHasher("sha256");
  for await (const chunk of file.stream()) hasher.update(chunk);
  const hash = hasher.digest("hex");
  if (hash !== entry.sha256) throw new Error(`Model SHA-256 mismatch for ${entry.file}`);
  return hash;
}
export function llamaBuild(version: string): number {
  const m = /(?:version:\s*(?:b)?|build\s*[:=]?\s*|\bb)(\d{4,})/i.exec(version);
  if (!m) throw new Error(`Cannot identify llama.cpp build: ${version.trim().slice(0, 120)}`);
  return Number(m[1]);
}
