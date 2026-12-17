import { afterAll, beforeAll, expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { startServer } from "../../server/index";
import { loadConfig } from "../../server/config";
import { START_FEN } from "../../shared/constants";
import { fenImportResultSchema, positionViewSchema } from "../../shared/schemas";
import { readJson } from "../../server/http/middleware";
import { positionRequestSchema } from "../../shared/schemas";
import corpus from "../fixtures/positions.json";

let app: Awaited<ReturnType<typeof startServer>>;
let dir: string;
beforeAll(async () => {
  dir = mkdtempSync(join(tmpdir(), "talking-stockfish-position-"));
  app = await startServer({ ...loadConfig({ NARRATOR_PROVIDER: "llama", STOCKFISH_PATH: join(dir, "missing-stockfish"), DB_PATH: join(dir, "app.db"), LOG_LEVEL: "error", NARRATOR_MODE: "template" }), PORT: 0 });
});
afterAll(async () => { await app?.close(); if (dir) rmSync(dir, { recursive: true, force: true }); });
const post = (path: string, body: unknown) => fetch(new URL(path, app.server.url), { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });

test("every corpus case behaves through tolerant import with no Stockfish", async () => {
  for (const row of corpus) {
    const res = await post("/api/import/fen", { input: row.input });
    expect(res.headers.get("x-request-id")).toBeTruthy();
    if ("reason" in row) {
      expect(res.status).toBe(422);
      expect((await res.json()).error).toMatchObject({ code: "invalid_fen", details: { reason: row.reason } });
    } else {
      expect(res.status).toBe(200);
      const result = fenImportResultSchema.parse(await res.json());
      expect(result.fen).toBe(row.fen!);
      expect(result.warnings.map(w => w.code)).toEqual(row.warnings!);
    }
  }
});

test("start board, move list, SAN, lastMove and history are computed by API", async () => {
  const res = await post("/api/position", { fen: START_FEN });
  expect(res.status).toBe(200);
  const start = positionViewSchema.parse(await res.json());
  expect(start.board).toEqual(["rnbqkbnr", "pppppppp", "........", "........", "........", "........", "PPPPPPPP", "RNBQKBNR"]);
  expect(start.legalMoves).toHaveLength(20);
  expect(start.history).toBeUndefined();
  const moved = positionViewSchema.parse(await (await post("/api/position", { fen: START_FEN, moves: ["e2e4", "e7e5", "g1f3"] })).json());
  expect(moved.turn).toBe("b");
  expect(moved.moveNumber).toBe(2);
  expect(moved.history?.map(m => m.san)).toEqual(["e4", "e5", "Nf3"]);
  expect(moved.lastMove).toEqual({ uci: "g1f3", san: "Nf3" });
  const empty = await (await post("/api/position", { fen: START_FEN, moves: [] })).json();
  expect(empty.history).toEqual([]);
  expect(empty.lastMove).toBeUndefined();
});

test("illegal later move returns its ply; no partial result is committed", async () => {
  const res = await post("/api/position", { fen: START_FEN, moves: ["e2e4", "e7e4"] });
  expect(res.status).toBe(422);
  expect((await res.json()).error).toMatchObject({ code: "illegal_move", details: { move: "e7e4", ply: 2 } });
  expect((await (await post("/api/position", { fen: START_FEN })).json()).fen).toBe(START_FEN);
});

test("strict route rejects loose imports and soft repairs with named reasons", async () => {
  for (const [fen, reason] of [["startpos", "field_count"], ["4k3/8/8/8/8/8/8/4K3 w K - 0 1", "bad_castling"], ["4k3/8/8/8/8/8/8/4K3 w - d6 0 1", "bad_en_passant"]]) {
    const res = await post("/api/position", { fen });
    expect(res.status).toBe(422);
    expect((await res.json()).error.details.reason).toBe(reason);
  }
});

test("malformed JSON, schema errors, oversized bodies and methods use API errors", async () => {
  for (const body of [{}, { fen: 12 }, { fen: START_FEN, moves: ["e9e4"] }, { fen: START_FEN, extra: true }]) {
    const res = await post("/api/position", body);
    expect(res.status).toBe(400);
    expect((await res.json()).error.details.fields).toBeDefined();
  }
  const bad = await fetch(new URL("/api/position", app.server.url), { method: "POST", body: "{" });
  expect(bad.status).toBe(400);
  expect((await bad.json()).error.code).toBe("bad_request");
  const large = await post("/api/import/fen", { input: "x".repeat(1024 * 1024) });
  expect(large.status).toBe(413);
  expect((await large.json()).error.code).toBe("payload_too_large");
  for (const path of ["/api/position", "/api/import/fen"]) {
    const res = await fetch(new URL(path, app.server.url));
    expect(res.status).toBe(405);
    expect(res.headers.get("allow")).toBe("POST");
    expect((await res.json()).error.code).toBe("bad_request");
  }
});

test("chunked body without content-length still enforces the 1 MB boundary", async () => {
  const request = new Request("http://localhost/api/position", { method: "POST", body: new ReadableStream({ start(c) { c.enqueue(new Uint8Array(700000)); c.enqueue(new Uint8Array(700000)); c.close(); } }) });
  await expect(readJson(request, positionRequestSchema)).rejects.toMatchObject({ code: "payload_too_large" });
});

test("oversized HTTP stream is rejected and the next request completes", async () => {
  const response = await fetch(new URL("/api/import/fen", app.server.url), {
    method: "POST", signal: AbortSignal.timeout(2000),
    body: new ReadableStream({ start(c) { c.enqueue(new Uint8Array(700000)); c.enqueue(new Uint8Array(700000)); c.close(); } }),
  });
  expect(response.status).toBe(413);
  expect((await response.json()).error.code).toBe("payload_too_large");
  const next = await post("/api/position", { fen: START_FEN });
  expect(next.status).toBe(200);
  expect((await next.json()).fen).toBe(START_FEN);
});
