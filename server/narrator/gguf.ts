import { open } from "node:fs/promises";

const quants: Record<number, string> = { 0: "F32", 1: "F16", 2: "Q4_0", 3: "Q4_1", 7: "Q8_0", 8: "Q5_0", 9: "Q5_1", 10: "Q2_K", 11: "Q3_K_S", 12: "Q3_K_M", 13: "Q3_K_L", 14: "Q4_K_S", 15: "Q4_K_M", 16: "Q5_K_S", 17: "Q5_K_M", 18: "Q6_K", 30: "BF16" };
export interface GgufMetadata { name: string; architecture: string; quantization: string; contextLength: number | null; license: string; source: string }

// Read metadata only, in a bounded window; never allocate tokenizer arrays or tensor data.
export async function readGguf(path: string): Promise<GgufMetadata> {
  const file = await open(path, "r");
  try {
    const size = (await file.stat()).size, limit = Math.min(size, 64 * 1024 * 1024);
    let position = 0, window = Buffer.alloc(0), windowAt = 0;
    const bytes = async (n: number) => {
      if (!Number.isSafeInteger(n) || n < 0 || n > 1024 * 1024 || position + n > limit) throw new Error("Invalid or excessive GGUF metadata");
      if (position < windowAt || position + n > windowAt + window.length) {
        windowAt = position; window = Buffer.alloc(Math.min(Math.max(n, 65536), limit - position));
        const { bytesRead } = await file.read(window, 0, window.length, position); window = window.subarray(0, bytesRead);
      }
      const result = window.subarray(position - windowAt, position - windowAt + n); position += n;
      if (result.length !== n) throw new Error("Truncated GGUF header");
      return result;
    };
    const u32 = async () => (await bytes(4)).readUInt32LE();
    const u64 = async () => { const n = Number((await bytes(8)).readBigUInt64LE()); if (!Number.isSafeInteger(n)) throw new Error("Excessive GGUF length"); return n; };
    const string = async (keep: boolean) => { const n = await u64(); if (n > limit - position) throw new Error("Truncated GGUF string"); if (!keep) { position += n; return ""; } return (await bytes(n)).toString("utf8"); };
    if ((await bytes(4)).toString() !== "GGUF" || ![2, 3].includes(await u32())) throw new Error("Expected a GGUF v2/v3 file");
    await u64(); const count = await u64(); if (count > 100000) throw new Error("Excessive GGUF metadata count");
    const values: Record<string, string | number> = {};
    const scalarSizes: Record<number, number> = { 0: 1, 1: 1, 2: 2, 3: 2, 4: 4, 5: 4, 6: 4, 7: 1, 10: 8, 11: 8, 12: 8 };
    const value = async (type: number, keep: boolean): Promise<string | number> => {
      if (type === 8) return string(keep);
      if (type === 9) {
        const element = await u32(), length = await u64();
        if (length > 2000000 || element === 9) throw new Error("Invalid GGUF array");
        if (element === 8) for (let i = 0; i < length; i++) await string(false);
        else { const width = scalarSizes[element]; if (!width || position + width * length > limit) throw new Error("Invalid GGUF array size"); position += width * length; }
        return 0;
      }
      const width = scalarSizes[type]; if (!width) throw new Error("Unknown GGUF value type");
      const b = await bytes(width);
      return !keep ? 0 : type === 4 ? b.readUInt32LE() : type === 10 ? Number(b.readBigUInt64LE()) : type === 5 ? b.readInt32LE() : type === 0 ? b[0]! : 0;
    };
    for (let i = 0; i < count; i++) {
      const key = await string(true), type = await u32();
      const keep = /^(general\.(name|architecture|file_type|license|source\.url|url)|[a-z0-9_]+\.context_length)$/.test(key);
      const result = await value(type, keep); if (keep) values[key] = result;
    }
    const architecture = String(values["general.architecture"] ?? "unknown"), context = values[`${architecture}.context_length`];
    return { name: String(values["general.name"] ?? ""), architecture, quantization: quants[Number(values["general.file_type"])] ?? `type ${values["general.file_type"] ?? "unknown"}`, contextLength: typeof context === "number" && context > 0 ? context : null, license: String(values["general.license"] ?? "Unknown; review the source licence"), source: String(values["general.source.url"] ?? values["general.url"] ?? "Local file") };
  } finally { await file.close(); }
}
export function architectureFloor(architecture: string): string | null { return architecture === "gemma4" ? "b10287" : null; }
export async function hashFile(path: string, signal?: AbortSignal): Promise<string> {
  const hasher = new Bun.CryptoHasher("sha256");
  const file = await open(path, "r"), buffer = Buffer.alloc(1024 * 1024);
  try { while (true) { signal?.throwIfAborted(); const { bytesRead } = await file.read(buffer, 0, buffer.length); if (!bytesRead) break; hasher.update(buffer.subarray(0, bytesRead)); } }
  finally { await file.close(); }
  signal?.throwIfAborted(); return hasher.digest("hex");
}
