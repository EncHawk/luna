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
    expect(stdout).toContain("Doctor failed: 1 required check(s) failed.");
    expect(stdout).not.toContain("Doctor passed");
    expect(stderr).toBe("");
  } finally { rmSync(dir, { recursive: true, force: true }); }
});
