import { expect, test } from "bun:test";
import type { AnalysisResult, Color } from "../../shared/types";
import { classifyAnalysis, classifyMove } from "../../server/facts/classify";
import { moveAccuracy, gameAccuracy } from "../../server/review/accuracy";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
const moves = Position.fromStrictFen(START_FEN).legalMoves();
function result(winPct: number, mate: number | null = null): AnalysisResult {
  const score = { cp: mate === null ? 0 : null, mate, winPct };
  return { fen: START_FEN, depth: 16, multipv: 3, engine: "fixture", score, terminal: null, winner: null, evidence: null, lines: [0, 1, 2].map(i => ({ rank: i + 1, move: moves[i]!, score: { ...score, winPct: winPct - i * 5 }, depth: 16, pvUci: [moves[i]!.uci], pvSan: [moves[i]!.san] })) };
}
for (const [loss, label] of [[0, "best"], [.5, "best"], [.5001, "good"], [4.9, "good"], [5, "inaccuracy"], [9.9, "inaccuracy"], [10, "mistake"], [14.9, "mistake"], [15, "blunder"], [100, "blunder"]] as const) {
  test(`classification boundary ${loss}: ${label}`, () => expect(classifyMove(loss, false, false)).toBe(label));
}
test("best and only-move precedence includes exact 15-point line2 boundary", () => {
  const before = result(80), after = result(20);
  before.lines[1]!.score.winPct = 65.1;
  expect(classifyAnalysis(before, after, moves[0]!, "w").classification).toBe("best");
  before.lines[1]!.score.winPct = 65;
  expect(classifyAnalysis(before, after, moves[0]!, "w").classification).toBe("only_move");
  expect(classifyAnalysis(before, after, moves[2]!, "w").classification).toBe("blunder");
  before.lines = before.lines.slice(0, 1);
  expect(classifyAnalysis(before, after, moves[0]!, "w").classification).toBe("best");
});
for (const color of ["w", "b"] as Color[]) test(`loss and mate flags are mover relative for ${color}`, () => {
  const orient = (win: number) => color === "w" ? win : 100 - win;
  const before = result(orient(80)), after = result(orient(70));
  expect(classifyAnalysis(before, after, moves[2]!, color)).toMatchObject({ winBefore: 80, winAfter: 70, loss: 10, classification: "mistake", flags: [] });
  after.score!.winPct = orient(90); expect(classifyAnalysis(before, after, moves[2]!, color).loss).toBe(0);
  before.score = { cp: null, mate: color === "w" ? 3 : -3, winPct: orient(100) };
  expect(classifyAnalysis(before, after, moves[2]!, color).flags).toEqual(["missed_mate"]);
  after.score = { cp: null, mate: color === "w" ? 8 : -8, winPct: orient(100) };
  expect(classifyAnalysis(before, after, moves[2]!, color).flags).toEqual([]);
  after.score.mate = 0; after.winner = color; after.terminal = "checkmate";
  expect(classifyAnalysis(before, after, moves[2]!, color).flags).toEqual([]);
  before.score.mate = color === "w" ? -3 : 3; after.winner = null; after.score = { cp: 0, mate: null, winPct: 50 };
  expect(classifyAnalysis(before, after, moves[2]!, color).flags).toEqual([]);
});
test("accuracy endpoints, monotonic decay and per-side arithmetic mean", () => {
  expect(moveAccuracy(0)).toBe(100); expect(moveAccuracy(-1)).toBe(100); expect(moveAccuracy(100)).toBe(0);
  expect(moveAccuracy(5)).toBeCloseTo(103.1668 * Math.exp(-.04354 * 5) - 3.1669, 10);
  for (let i = 1; i <= 100; i++) expect(moveAccuracy(i)).toBeLessThanOrEqual(moveAccuracy(i - 1));
  expect(gameAccuracy([])).toEqual({ white: null, black: null });
  expect(gameAccuracy([{ color: "w", accuracy: 100 }, { color: "b", accuracy: 20 }, { color: "w", accuracy: 80 }])).toEqual({ white: 90, black: 20 });
});
