import { expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { availableMemory, parseVmStat, requireModelMemory } from "../../server/narrator/memory";
const recorded = readFileSync(new URL("../fixtures/vm-stat-macos.txt", import.meta.url), "utf8");

test("recorded macOS vm_stat includes reclaimable pages with its actual page size", () => {
  // (4168 free + 216187 inactive + 861 speculative + 2 purgeable) × 16384.
  expect(parseVmStat(recorded)).toBe(3624435712);
  expect(availableMemory({ platform: "darwin", vmStat: () => recorded, freeMemory: () => 134479872 })).toEqual({ availableBytes: 3624435712, method: "vm_stat" });
  expect(parseVmStat(recorded.replace("16384 bytes", "4096 bytes"))).toBe(906108928);
});
for (const [name, output] of [
  ["missing page size", recorded.replace("page size of", "size")],
  ["missing field", recorded.replace(/^Pages inactive:.*\n/m, "")],
  ["negative count", recorded.replace(/^Pages free:.*$/m, "Pages free: -1.")],
  ["fractional count", recorded.replace(/^Pages free:.*$/m, "Pages free: 1.5.")],
  ["duplicate field", recorded + "Pages free: 1.\n"],
  ["unsafe byte total", recorded.replace(/^Pages free:.*$/m, "Pages free: 9007199254740991.")],
] as const) test(`vm_stat ${name} falls back to a labelled conservative measurement`, () => {
  expect(() => parseVmStat(output)).toThrow();
  expect(availableMemory({ platform: "darwin", vmStat: () => output, freeMemory: () => 1234 })).toEqual({ availableBytes: 1234, method: "os.freemem" });
});
test("failed vm_stat command falls back; other platforms never run that command", () => {
  const vmStat = () => { throw new Error("command failed/timed out"); };
  expect(availableMemory({ platform: "darwin", vmStat, freeMemory: () => 5678 })).toEqual({ availableBytes: 5678, method: "os.freemem" });
  expect(availableMemory({ platform: "linux", vmStat, freeMemory: () => 9012 })).toEqual({ availableBytes: 9012, method: "os.freemem" });
});
test("unavailable, negative, nonfinite or throwing measurements never allow a model load", () => {
  for (const freeMemory of [() => NaN, () => Infinity, () => -1, () => { throw new Error("unavailable"); }]) {
    const memory = availableMemory({ platform: "linux", freeMemory });
    expect(memory).toEqual({ availableBytes: null, method: "unavailable" });
    expect(() => requireModelMemory(100, memory)).toThrow("RAM measurement failed");
  }
  expect(() => requireModelMemory(100, { availableBytes: NaN, method: "os.freemem" })).toThrow();
});
test("the 1.3 memory factor is unchanged and enforced at its exact byte boundary", () => {
  expect(() => requireModelMemory(100, { availableBytes: 129, method: "vm_stat" })).toThrow("need 130");
  expect(requireModelMemory(100, { availableBytes: 130, method: "vm_stat" })).toEqual({ availableBytes: 130, method: "vm_stat" });
  expect(() => requireModelMemory(229312224, { availableBytes: 298105891, method: "vm_stat" })).toThrow("298105892");
  expect(requireModelMemory(229312224, { availableBytes: 298105892, method: "vm_stat" }).availableBytes).toBe(298105892);
});

test("low-memory diagnostics name the measurement, requirement and recovery action", () => {
  try { requireModelMemory(229312224, { availableBytes: 134479872, method: "vm_stat" }); throw new Error("gate allowed load"); }
  catch (error) {
    const message = (error as Error).message;
    for (const detail of ["134479872", "vm_stat", "298105892", "MiB", "smaller installed model", "restart"]) expect(message).toContain(detail);
  }
  expect(() => requireModelMemory(100, { availableBytes: null, method: "unavailable" })).toThrow("need 130 bytes");
});
