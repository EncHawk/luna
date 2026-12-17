import { execFileSync } from "node:child_process";
import { freemem, platform } from "node:os";
import type { AvailableMemory } from "../../shared/types";

export function parseVmStat(output: string): number {
  const pageSize = Number(/page size of (\d+) bytes/.exec(output)?.[1]);
  if (!Number.isSafeInteger(pageSize) || pageSize <= 0) throw new Error("Invalid vm_stat page size");
  let pages = 0;
  for (const name of ["free", "inactive", "speculative", "purgeable"]) {
    const matches = [...output.matchAll(new RegExp(`^Pages ${name}:\\s+(\\d+)\\.\\s*$`, "gm"))];
    if (matches.length !== 1) throw new Error(`Missing or duplicate vm_stat ${name} count`);
    const count = Number(matches[0]![1]);
    if (!Number.isSafeInteger(count)) throw new Error("Invalid vm_stat page count");
    pages += count;
  }
  const bytes = pages * pageSize;
  if (!Number.isSafeInteger(bytes) || bytes < 0) throw new Error("Invalid vm_stat available bytes");
  return bytes;
}

export function availableMemory(options: { platform?: string; vmStat?: () => string; freeMemory?: () => number } = {}): AvailableMemory {
  if ((options.platform ?? platform()) === "darwin") {
    try {
      const output = (options.vmStat ?? (() => execFileSync("/usr/bin/vm_stat", { encoding: "utf8", timeout: 1000, maxBuffer: 32768 })))();
      return { availableBytes: parseVmStat(output), method: "vm_stat" };
    } catch { /* Fall back to a conservative lower bound when reclaimable pages cannot be read. */ }
  }
  try {
    const bytes = (options.freeMemory ?? freemem)();
    if (Number.isSafeInteger(bytes) && bytes >= 0) return { availableBytes: bytes, method: "os.freemem" };
  } catch { /* An unknown measurement must never permit a model load. */ }
  return { availableBytes: null, method: "unavailable" };
}

export function requireModelMemory(modelBytes: number, memory = availableMemory()): AvailableMemory {
  const required = Math.ceil(modelBytes * 1.3);
  if (memory.availableBytes === null || !Number.isSafeInteger(memory.availableBytes) || memory.availableBytes < 0) throw new Error(`Available RAM measurement failed via ${memory.method}; available memory unknown; need ${required} bytes (${(required / 1048576).toFixed(1)} MiB, model size × 1.3). Check system memory reporting or choose Template in Settings; retry after restarting the app.`);
  if (memory.availableBytes < required) throw new Error(`Insufficient available RAM: ${memory.availableBytes} bytes (${(memory.availableBytes / 1048576).toFixed(1)} MiB) via ${memory.method}; need ${required} bytes (${(required / 1048576).toFixed(1)} MiB, model size × 1.3). Using template mode. Close memory-heavy apps or choose a smaller installed model in Settings, then restart the app to retry`);
  return memory;
}
