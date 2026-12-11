import { expect, test } from "bun:test";
import { START_FEN } from "../../shared/constants";
import { chapterInputSchema, exploreOptionsSchema, prepFen } from "../../shared/prep";
import type { AnalysisResult } from "../../shared/types";
import { canonicalChapter } from "../../server/prep/studies";
import { Theory } from "../../server/prep/theory";
import { explore, graftExploration, startExploration } from "../../server/prep/explore";
import { Position } from "../../server/chess/position";
import { openDatabase } from "../../server/db";
import { PrepAnalysis } from "../../server/engine/prep";
import { prepRepository } from "../../server/db/repos/opening-prep";
import { studiesRepository } from "../../server/db/repos/studies";
const chapter = { ...canonicalChapter(chapterInputSchema.parse({ studyId: "s", title: "Test", repertoire: "b" })), id: "c", revision: 0 };
function analysis(fen: string): AnalysisResult {
  const p = Position.fromStrictFen(fen), lines = p.legalMoves().slice(0, 3).map((move, index) => ({ rank: index + 1, move, depth: 10, score: { cp: index ? -100 : 100, mate: null, winPct: index ? 25 : 75 }, pvUci: [move.uci], pvSan: [move.san] }));
  return { fen, depth: 10, multipv: 3, engine: "Fixture", terminal: lines.length ? null : "stalemate", winner: null, score: lines[0]?.score ?? { cp: 0, mate: null, winPct: 50 }, lines, evidence: null };
}
test("exploration is explicit, sequential, position bounded and labels beyond-theory/critical/opponent tries", async () => {
  const options = exploreOptionsSchema.parse({ maxPositions: 3, maxPlies: 2, movetime: 100, nodes: 1000 }), snapshot = startExploration(chapter, [], options);
  let calls = 0, live = 0, max = 0; const events: string[] = [];
  await explore(chapter, snapshot, { async analyze(fen, opts) { expect(opts.nodeLimit).toBe(1000); live++; max = Math.max(max, live); calls++; await Promise.resolve(); live--; return analysis(fen); } }, new Theory([]), () => new Set(), new AbortController().signal, () => {}, event => events.push(event));
  expect(calls).toBe(3); expect(max).toBe(1); expect(snapshot.results).toHaveLength(3); expect(snapshot.status).toBe("complete");
  expect(snapshot.results[0]!.insights.map(i => i.kind)).toContain("critical"); expect(snapshot.results[0]!.insights.map(i => i.kind)).toContain("novelty"); expect(snapshot.results[0]!.insights.map(i => i.kind)).toContain("surprise");
  expect(events.filter(event => event === "position")).toHaveLength(3);
});
test("cancel/resume keeps frontier and completed cache; transposition identity omits clocks", async () => {
  const db = openDatabase(":memory:"), repo = studiesRepository(db), study = repo.create("S"); const stored = repo.add({ ...chapter, studyId: study.id });
  const controller = new AbortController(); let calls = 0;
  const engine = new PrepAnalysis({ async analyze(fen) { calls++; return analysis(fen); } }, prepRepository(db));
  const snapshot = startExploration(stored, [], exploreOptionsSchema.parse({ depth: 10, maxPositions: 3 }));
  try {
    await explore(stored, snapshot, engine, new Theory([]), () => new Set(), controller.signal, value => repo.saveExploration(value), (event) => { if (event === "position") controller.abort(); });
    expect(snapshot.status).toBe("paused"); expect(snapshot.results).toHaveLength(1); expect(snapshot.frontier.length).toBeGreaterThan(0);
    const resumed = repo.exploration(snapshot.id);
    await explore(stored, resumed, engine, new Theory([]), () => new Set(), new AbortController().signal, () => {}, () => {});
    expect(resumed.results).toHaveLength(3); expect(calls).toBe(3); expect(resumed.visited).toContain(prepFen(START_FEN.replace("0 1", "90 20")));
    const second = startExploration(stored, [], exploreOptionsSchema.parse({ depth: 10, maxPositions: 1 }));
    await explore(stored, second, engine, new Theory([]), () => new Set(), new AbortController().signal, () => {}, () => {}); expect(calls).toBe(3);
  } finally { db.close(); }
});
test("wall budget aborts an active search, persists paused frontier and never marks interrupted result", async () => {
  const snapshot = startExploration(chapter, [], exploreOptionsSchema.parse({ totalMs: 200 })); let aborted = false;
  await explore(chapter, snapshot, { async analyze(_fen, opts) { await new Promise<void>(resolve => opts.signal!.addEventListener("abort", () => resolve(), { once: true })); aborted = true; opts.signal!.throwIfAborted(); return analysis(START_FEN); } }, new Theory([]), () => new Set(), new AbortController().signal, () => {}, () => {});
  expect(aborted).toBe(true); expect(snapshot.status).toBe("paused"); expect(snapshot.results).toHaveLength(0); expect(snapshot.frontier).toHaveLength(1);
});
test("grafting engine branches preserves user annotations and verifies every move", () => {
  const result = { path: [], analysis: analysis(START_FEN), insights: [], narration: [] };
  const merged = graftExploration(chapter, result, exploreOptionsSchema.parse({ branching: 2 }));
  expect(merged.children).toHaveLength(2); merged.children[0]!.comment = "My plan";
  const again = graftExploration(merged, result, exploreOptionsSchema.parse({ branching: 2 })); expect(again.children[0]!.comment).toBe("My plan");
  const invalid = { ...result, analysis: { ...result.analysis, lines: [{ ...result.analysis.lines[0]!, pvUci: ["e2e5"] }] } };
  expect(() => graftExploration(chapter, invalid, exploreOptionsSchema.parse({}))).toThrow("Illegal");
});
