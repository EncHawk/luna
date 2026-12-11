import { expect, test } from "bun:test";
import { mkdtempSync, writeFileSync, rmSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { openDatabase } from "../../server/db";
import { studiesRepository } from "../../server/db/repos/studies";
import { prepRepository } from "../../server/db/repos/opening-prep";
import { PrepAnalysis } from "../../server/engine/prep";
import { prepRoutes } from "../../server/http/prep-routes";
import { importChapters } from "../../server/prep/studies";
import { Position } from "../../server/chess/position";
import { readSse } from "../../web/api/stream";
import type { AnalysisResult } from "../../shared/types";
const tsv = "eco\tname\tpgn\nC20\tKing's Pawn\t1. e4 e5\n";
function result(fen: string): AnalysisResult {
  const p = Position.fromStrictFen(fen), lines = p.legalMoves().slice(0, 3).map((move, index) => ({ rank: index + 1, move, depth: 10, score: { cp: 20 - index * 10, mate: null, winPct: 52 - index }, pvUci: [move.uci], pvSan: [move.san] }));
  return { fen, depth: 10, multipv: 3, engine: "Fixture", terminal: null, winner: null, score: lines[0]!.score, lines, evidence: null };
}
test("SSE exploration persists chapter grafts and snapshots atomically and resumes without duplicate searches", async () => {
  const dir = mkdtempSync(join(tmpdir(), "prep-contract-")), path = join(dir, "app.db"); let db = openDatabase(path); writeFileSync(join(dir, "openings.tsv"), tsv);
  let calls = 0; const repo = studiesRepository(db), study = repo.create("Study"), chapter = repo.add(importChapters("1.e4 e5 *", study.id, "w")[0]!);
  const engine = new PrepAnalysis({ async analyze(fen) { calls++; return result(fen); } }, prepRepository(db));
  const routes = prepRoutes(db, (_method, handler) => async req => handler(req), () => join(dir, "openings.tsv"), undefined, engine);
  const run = async (resumeId?: string) => {
    const response = await routes["/api/prep/explore"](new Request("http://local/api/prep/explore", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ chapterId: chapter.id, path: ["e2e4", "e7e5"], options: { depth: 10, movetime: 50, maxPositions: 2, totalMs: 2000 }, ...(resumeId ? { resumeId } : {}) }) }));
    const events = []; for await (const event of readSse(response)) { expect(event.event).not.toBe("error"); events.push({ kind: event.event, data: JSON.parse(event.data) }); } return events;
  };
  try {
    const events = await run(), done = events.filter(event => event.kind === "snapshot").at(-1)!.data;
    expect(done.results).toHaveLength(2); expect(done.status).toBe("complete"); expect(calls).toBe(2);
    expect(repo.chapter(chapter.id).children[0]!.children[0]!.children.length).toBeGreaterThan(0);
    const saved = repo.chapter(chapter.id); expect(saved.revision).toBe(2); expect(saved.children[0]!.children[0]!.children[0]!.prepStatus).toBe("engine");
    await run(done.id); expect(calls).toBe(2);
    db.close(); db = openDatabase(path); const reopened = studiesRepository(db); expect(reopened.exploration(done.id).results).toHaveLength(2); expect(reopened.chapter(chapter.id).revision).toBe(2);
  } finally { db.close(); rmSync(dir, { recursive: true, force: true }); }
});
test("concurrent annotation edit survives a completed engine graft", async () => {
  const dir = mkdtempSync(join(tmpdir(), "prep-edit-")); writeFileSync(join(dir, "openings.tsv"), tsv); const db = openDatabase(":memory:"), repo = studiesRepository(db), study = repo.create("S"), chapter = repo.add(importChapters("1.e4 *", study.id)[0]!);
  const started = Promise.withResolvers<void>(), gate = Promise.withResolvers<void>();
  const engine = new PrepAnalysis({ async analyze(fen) { started.resolve(); await gate.promise; return result(fen); } }, prepRepository(db));
  const routes = prepRoutes(db, (_method, handler) => async req => handler(req), () => join(dir, "openings.tsv"), undefined, engine);
  try {
    const response = await routes["/api/prep/explore"](new Request("http://local/api/prep/explore", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ chapterId: chapter.id, options: { depth: 10, movetime: 50, maxPositions: 1, totalMs: 2000 } }) }));
    const reading = (async () => { for await (const event of readSse(response)) expect(event.event).not.toBe("error"); })();
    await started.promise; repo.save(chapter.id, 0, { ...chapter, rootComment: "My concurrent plan" }); gate.resolve(); await reading;
    expect(repo.chapter(chapter.id).rootComment).toBe("My concurrent plan"); expect(repo.chapter(chapter.id).revision).toBe(2);
  } finally { gate.resolve(); db.close(); rmSync(dir, { recursive: true, force: true }); }
});

test("portable JSON fixture has a canonical chapter, bounded options and resumable frontier", async () => {
  const fixture = await Bun.file(new URL("../fixtures/prep-studio.json", import.meta.url)).json();
  const { chapterInputSchema, exploreOptionsSchema } = await import("../../shared/prep");
  const { canonicalChapter } = await import("../../server/prep/studies");
  const { id, ...input } = fixture.chapter;
  expect(canonicalChapter(chapterInputSchema.parse(input)).children).toEqual(fixture.chapter.children);
  expect(exploreOptionsSchema.parse(fixture.options)).toEqual(fixture.options);
  expect(fixture.exploration.frontier).toEqual([{ path: [], ply: 0 }]);
  expect(Position.fromStrictFen(fixture.observation.fen).legalMoves().find(move => move.uci === fixture.observation.move)!.san).toBe(fixture.observation.san);
});
