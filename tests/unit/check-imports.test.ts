import { expect, test } from "bun:test";
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { checkImports } from "../../scripts/check-imports";

test("import scanner detects forbidden imports and cycles, including re-exports", async () => {
  const root = mkdtempSync(join(tmpdir(), "talking-stockfish-imports-"));
  try {
    for (const path of ["shared", "server/chess", "server/engine", "web"]) mkdirSync(join(root, path), { recursive: true });
    writeFileSync(join(root, "web/App.ts"), 'export * from "../server/chess/position"; type T = import("../server/engine/a").T;');
    writeFileSync(join(root, "server/chess/position.ts"), 'import "../engine/a";');
    writeFileSync(join(root, "server/engine/a.ts"), 'import "../chess/position";');
    const errors = await checkImports(root);
    expect(errors.some(e => e.includes("web/App.ts: forbidden"))).toBe(true);
    expect(errors.some(e => e.includes("server/chess/position.ts: forbidden"))).toBe(true);
    expect(errors.some(e => e.includes("Import cycle"))).toBe(true);
    expect(errors.some(e => e.includes("web/App.ts: forbidden import server/engine/a.ts"))).toBe(true);
  } finally { rmSync(root, { recursive: true, force: true }); }
});
