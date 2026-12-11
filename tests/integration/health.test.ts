import { afterEach, expect, test } from "bun:test";
import { mkdtempSync, chmodSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server/index";
import { loadConfig } from "../../server/config";
import { healthSchema } from "../../shared/schemas";

const apps: Awaited<ReturnType<typeof startServer>>[] = [];
const dirs: string[] = [];
afterEach(async () => {
  await Promise.all(apps.splice(0).map(app => app.close()));
  for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true });
});
async function launch(missing = false, badDb = false) {
  const dir = mkdtempSync(join(tmpdir(), "talking-stockfish-health-"));
  dirs.push(dir);
  const path = join(dir, "fake-stockfish");
  await Bun.write(path, `#!/bin/sh\nexec '${process.execPath}' '${new URL("../fixtures/fake-uci.ts", import.meta.url).pathname}'\n`);
  chmodSync(path, 0o755);
  const app = await startServer({
    ...loadConfig({ NARRATOR_PROVIDER: "llama", ENGINE_POOL_SIZE: "1", STOCKFISH_PATH: missing ? join(dir, "missing") : path, DB_PATH: badDb ? dir : join(dir, "app.db"), NARRATOR_MODE: "template", LOG_LEVEL: "error" }),
    PORT: 0, // Internal test harness asks the OS for a free port; env ports remain 1..65535.
  });
  apps.push(app);
  return app;
}
test("GET health includes the actual UCI name, database status and request id", async () => {
  const { server } = await launch();
  const response = await fetch(new URL("/api/health", server.url));
  expect(response.status).toBe(200);
  expect(response.headers.get("X-Request-Id")).toBeTruthy();
  const body = healthSchema.parse(await response.json());
  expect(body).toMatchObject({ ok: true, engine: { name: "Fake Stockfish 17.1", poolSize: 1, busy: 0, state: "idle" }, db: { ok: true }, narrator: { state: "template" }, maia: { available: false } });
  expect(body.narrator.memory).toBeDefined();
  expect(["vm_stat", "os.freemem", "unavailable"]).toContain(body.narrator.memory!.method);
  expect(body.narrator.memory!.availableBytes === null || body.narrator.memory!.availableBytes >= 0).toBe(true);
  expect(server.hostname).toBe("127.0.0.1");
});
test("missing engine is an honest 503 with a diagnostic", async () => {
  const { server } = await launch(true);
  const response = await fetch(new URL("/api/health", server.url));
  expect(response.status).toBe(503);
  const body = healthSchema.parse(await response.json());
  expect(body.engine).toMatchObject({ name: null, version: null, poolSize: 0, state: "dead" });
  expect(body.engine.error).toContain("STOCKFISH_PATH");
  expect(body.ok).toBe(false);
});
test("database failure, method mismatch and unknown route", async () => {
  const { server } = await launch(false, true);
  const response = await fetch(new URL("/api/health", server.url));
  expect(response.status).toBe(503);
  expect((await response.json()).db.ok).toBe(false);
  const post = await fetch(new URL("/api/health", server.url), { method: "POST" });
  expect(post.status).toBe(405);
  expect(post.headers.get("Allow")).toBe("GET");
  expect((await fetch(new URL("/api/unknown", server.url))).status).toBe(404);
});
