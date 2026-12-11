import { expect, test } from "bun:test";
import { openDatabase } from "../../server/db";
import { studiesRepository } from "../../server/db/repos/studies";
import { memoryRepository } from "../../server/db/repos/prep-memory";
import { cardsRepository } from "../../server/db/repos/cards";
import { gamesRepository } from "../../server/db/repos/games";
import { prepRepository } from "../../server/db/repos/opening-prep";
import { PrepAnalysis } from "../../server/engine/prep";
import { prepMemoryRoutes } from "../../server/http/prep-memory-routes";
import { canonicalChapter, importChapters } from "../../server/prep/studies";
import { chapterInputSchema, exploreOptionsSchema } from "../../shared/prep";
import { START_FEN } from "../../shared/constants";
import { Position } from "../../server/chess/position";
import type { AnalysisResult } from "../../shared/types";
import { observation } from "../../server/prep/memory";
import { repertoireIndex } from "../../server/prep/explore";
import { Theory } from "../../server/prep/theory";
import { parseOpeningLines } from "../../server/chess/openings";
import { parsePgnText } from "../../server/chess/pgn";
import { gradeCard } from "../../server/training/deck";
const book = new Theory(parseOpeningLines("eco\tname\tpgn\nC20\tKing Pawn\t1. e4 e5\n"));
function analysis(fen: string, winPct = 75): AnalysisResult {
  const p = Position.fromStrictFen(fen), move = p.legalMoves().find(move => move.uci === "e2e4") ?? p.legalMoves()[0]!;
  const score = { cp: winPct > 50 ? 100 : -200, mate: null, winPct };
  return { fen, depth: 10, multipv: 3, engine: "Fixture", terminal: null, winner: null, score, lines: [{ rank: 1, move, depth: 10, score, pvUci: [move.uci], pvSan: [move.san] }], evidence: null };
}
const request = (path: string, value: unknown) => new Request(`http://local${path}`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(value) });

test("memory counts repeat practice, normalizes clocks, preserves pending and shows trend", () => {
  const db = openDatabase(":memory:"), memory = memoryRepository(db);
  const common = { chapterId: null, fen: START_FEN, move: "b1a3", side: "w" as const, bookKnown: true, bookMoves: ["e2e4"], repertoireMoves: new Set(["e2e4"]), preparedMoves: new Set<string>(), source: "practice" as const };
  try {
    const pending = observation({ ...common, id: "a", sourceId: "a", now: 1 }); memory.record(pending); expect(memory.list()[0]!.observation.classification).toBeNull();
    memory.record(observation({ ...common, id: "a", sourceId: "a", now: 2 }, analysis(START_FEN), analysis(Position.fromStrictFen(START_FEN).play(common.move).fen(), 20)));
    memory.record(observation({ ...common, fen: START_FEN.replace("0 1", "40 10"), id: "b", sourceId: "b", now: 3 }, analysis(START_FEN), analysis(Position.fromStrictFen(START_FEN).play(common.move).fen(), 60)));
    const row = memory.list()[0]!; expect(row.seenCount).toBe(2); expect(row.errorCount).toBe(2); expect(row.trend).toBe("improving"); expect(row.flags).toContain("leftTheory"); expect(row.flags).toContain("engineMistake");
    expect(() => memory.record({ ...pending, move: "d2d4" })).toThrow("different move");
  } finally { db.close(); }
});
test("practice records legal branches without silently adopting them, and feeds existing SM-2 cards", async () => {
  const db = openDatabase(":memory:"), studies = studiesRepository(db), study = studies.create("Prep");
  const chapter = studies.add(importChapters("1. e4 e5 *", study.id, "w")[0]!);
  const engine = new PrepAnalysis({ async analyze(fen) { return analysis(fen, fen === START_FEN ? 75 : 20); } }, prepRepository(db));
  const routes = prepMemoryRoutes(db, (_method, handler) => async req => handler(req), () => book, engine), id = crypto.randomUUID();
  try {
    const response = await routes["/api/prep/record"](request("/api/prep/record", { id, chapterId: chapter.id, path: [], move: "b1a3", options: { depth: 10 } }));
    const value = await response.json(); expect(value.observation.flags).toContain("repertoireDeviation"); expect(value.observation.flags).toContain("engineMistake"); expect(value.narration.moveRefs.length).toBeGreaterThan(0);
    expect(studies.chapter(chapter.id).children.find(node => node.uci === "b1a3")!.prepStatus).toBe("practice"); expect(repertoireIndex([studies.chapter(chapter.id)]).get(`w:${START_FEN.split(" ").slice(0, 4).join(" ")}`)!.has("b1a3")).toBe(false);
    const card = await (await routes["/api/prep/review"](request("/api/prep/review", { observationId: value.observation.id }))).json(); expect(card.created).toBe(1);
    expect((await (await routes["/api/prep/review"](request("/api/prep/review", { observationId: value.observation.id }))).json()).skipped).toBe(1);
    const due = cardsRepository(db).due(10)[0]!, graded = cardsRepository(db).grade(due.id, { move: "e2e4", ms: 100, hintsUsed: 0 }, gradeCard); expect(graded.correct).toBe(true); expect(graded.schedule.intervalDays).toBe(1);
  } finally { db.close(); }
});
test("local-game scans are idempotent, use cache/review verdicts and never search engines", async () => {
  const db = openDatabase(":memory:"), studies = studiesRepository(db), study = studies.create("White"), chapter = studies.add(canonicalChapter(chapterInputSchema.parse({ studyId: study.id, title: "Empty", repertoire: "w" })));
  const game = gamesRepository(db).save(parsePgnText("1. d4 d5 2. Nf3 Nc6 *")[0]!, "pgn", "local-game", "w");
  const cache = prepRepository(db), opts = { depth: 18, multipv: 3, movetime: 500 };
  cache.put(analysis(game.plies[0]!.fenBefore), opts); cache.put(analysis(game.plies[0]!.fenAfter, 20), opts);
  const routes = prepMemoryRoutes(db, (_method, handler) => async req => handler(req), () => book, new PrepAnalysis({ async analyze() { throw new Error("Scan must not run engine"); } }, cache));
  try {
    const first = await (await routes["/api/prep/scan"](request("/api/prep/scan", {}))).json(); expect(first.created).toBe(4); expect(first.pending).toBe(3);
    expect((await (await routes["/api/prep/scan"](request("/api/prep/scan", {}))).json()).created).toBe(0);
    const memory = memoryRepository(db).list(); expect(memory.find(row => row.fen === START_FEN)!.seenCount).toBe(1); expect(memory.find(row => row.fen === START_FEN)!.observation.classification).toBe("blunder");
    studies.remove(study.id); expect(memoryRepository(db).list().every(row => row.observation.chapterId === null)).toBe(true);
  } finally { db.close(); }
});
test("opponent surprise is distinct from the player's engine mistake", () => {
  const item = observation({ id: "a", chapterId: null, fen: START_FEN, move: "b1a3", side: "b", bookKnown: true, bookMoves: ["e2e4"], repertoireMoves: new Set(), preparedMoves: new Set(), source: "practice", sourceId: "a" }, analysis(START_FEN), analysis(Position.fromStrictFen(START_FEN).play("b1a3").fen(), 10));
  expect(item.flags).toContain("unpreparedSurprise"); expect(item.flags).not.toContain("engineMistake"); expect(item.flags).not.toContain("repertoireDeviation");
});
