import { afterEach, expect, test } from "bun:test";
import { mkdtempSync, rmSync, symlinkSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { outputFlag, safeOutput } from "../fixtures/safe-output";
import { createHash } from "node:crypto";
const executableHash = () => createHash("sha256").update(readFileSync(process.execPath)).digest("hex");
const dirs: string[] = [];
afterEach(() => { for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true }); });
test("fixture output flags never default to executable, and reject missing or unsafe paths", () => {
  expect(outputFlag("--log", [process.execPath, "fixture"])).toBeUndefined();
  for (const args of [[process.execPath, "fixture", "--log"], [process.execPath, "fixture", "--log", "--port"], [process.execPath, "fixture", "--log", process.execPath]]) expect(() => outputFlag("--log", args)).toThrow();
  for (const path of [process.execPath, "/Users/dilip/.bun/bin/codex", "relative.log", "/tmp/direct.log"]) expect(() => safeOutput(path)).toThrow();
  const dir = mkdtempSync(join(tmpdir(), "luna-fixture-safe-")); dirs.push(dir); const log = join(dir, "log"); expect(safeOutput(log)).toContain("luna-fixture-safe-");
  symlinkSync(process.execPath, log); expect(() => safeOutput(log)).toThrow();
});
test("fake llama with no output flags leaves the executable bytes untouched", async () => {
  const before = executableHash();
  const child = Bun.spawn([process.execPath, new URL("../fixtures/fake-llama.ts", import.meta.url).pathname, "--port", "0", "--scenario", "load-crash"], { stdout: "ignore", stderr: "pipe" });
  const stderr = await new Response(child.stderr).text(); expect(await child.exited).toBe(1); expect(stderr).toBe(""); expect(executableHash()).toBe(before); expect(Bun.file(process.execPath).size).toBeGreaterThan(1000000);
});
