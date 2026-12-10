import { openDatabase } from "../../server/db";
import { settingsRepository } from "../../server/db/repos/settings";
import { expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

test("doctor fails clearly when Stockfish is missing without faking green", async () => {
  const dir = mkdtempSync(join(tmpdir(), "talking-stockfish-doctor-"));
  try {
    const child = Bun.spawn([process.execPath, "run", "scripts/doctor.ts"], {
      env: { PATH: process.env.PATH, STOCKFISH_PATH: join(dir, "missing-stockfish"), NARRATOR_MODE: "template", DB_PATH: join(dir, "app.db") },
      stdout: "pipe", stderr: "pipe",
    });
    const [stdout, stderr, code] = await Promise.all([new Response(child.stdout).text(), new Response(child.stderr).text(), child.exited]);
    expect(code).toBe(1);
    expect(stdout).toContain("[FAIL] Stockfish:");
    expect(stdout).toContain("missing-stockfish");
    expect(stdout).toContain("[SKIP] Narrator: template mode");
    expect(stdout).toContain("[OK] Database:");
    expect(stdout).toMatch(/\[INFO\] Available RAM: (\d+|unknown) bytes via (vm_stat|os.freemem|unavailable)/);
    expect(stdout).toContain("Doctor failed: 1 required check(s) failed.");
    expect(stdout).not.toContain("Doctor passed");
    expect(stderr).toBe("");
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test("doctor follows persisted narrator preferences rather than stale environment defaults", async () => {
  const dir = mkdtempSync(join(tmpdir(), "luna-doctor-settings-")), path = join(dir, "app.db");
  try {
    const db = openDatabase(path); settingsRepository(db).save({ narratorMode: "template" }); db.close();
    const child = Bun.spawn([process.execPath, "run", "scripts/doctor.ts"], { env: { PATH: process.env.PATH, STOCKFISH_PATH: join(dir, "missing-stockfish"), NARRATOR_MODE: "model", LLAMA_SERVER_PATH: join(dir, "missing-llama"), DB_PATH: path }, stdout: "pipe", stderr: "pipe" });
    const output = await new Response(child.stdout).text(); expect(await child.exited).toBe(1); expect(output).toContain("[SKIP] Narrator: template mode"); expect(output).not.toContain("[FAIL] llama-server");
  } finally { rmSync(dir, { recursive: true, force: true }); }
});
