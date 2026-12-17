// Tiny metadata-only GGUF, deliberately contains no model tensors.
export function tinyGguf(architecture = "llama", name = "Tiny fixture", padding = 0) {
  const u32 = (n: number) => { const b = Buffer.alloc(4); b.writeUInt32LE(n); return b; };
  const u64 = (n: number) => { const b = Buffer.alloc(8); b.writeBigUInt64LE(BigInt(n)); return b; };
  const str = (s: string) => Buffer.concat([u64(Buffer.byteLength(s)), Buffer.from(s)]);
  const pairs = [
    ["general.name", 8, str(name)], ["general.architecture", 8, str(architecture)], ["general.file_type", 4, u32(15)],
    [`${architecture}.context_length`, 4, u32(32768)], ["general.license", 8, str("apache-2.0")],
    ["tokenizer.ggml.tokens", 9, Buffer.concat([u32(8), u64(2), str("one"), str("two")])],
  ] as const;
  return Buffer.concat([Buffer.from("GGUF"), u32(3), u64(0), u64(pairs.length), ...pairs.map(([key, type, value]) => Buffer.concat([str(key), u32(type), value])), Buffer.alloc(padding)]);
}
