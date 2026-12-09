import { expect, test } from "bun:test";
import { mistakeTags } from "../../server/facts/motifs";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { AnalysisResult, Probes, ReviewPly } from "../../shared/types";
import cases from "../fixtures/evidence-cases.json";
function tags(fen: string, played: string, best: string, loss = 15, flags: ReviewPly["flags"] = [], reply?: string, probes?: Probes) {
  const p = Position.fromStrictFen(fen), after = p.play(played), move = (uci: string) => p.legalMoves().find(m => m.uci === uci)!;
  const refutation = after.legalMoves().find(m => m.uci === reply);
  const score = { cp: 0, mate: null, winPct: 50 };
  const analysis: AnalysisResult = { fen: after.fen(), engine: "test", depth: 16, multipv: 1, terminal: null, winner: null, evidence: null, score, lines: refutation ? [{ rank: 1, move: refutation, score, depth: 16, pvUci: [refutation.uci], pvSan: [refutation.san] }] : [] };
  return mistakeTags({ fenBefore: fen, move: move(played), bestMove: move(best), loss, flags }, analysis, probes);
}
test("theme fallbacks distinguish positional and endgame mistakes; small losses get neither", () => {
  expect(tags(START_FEN, "e2e4", "d2d4")).toEqual(["positional"]);
  expect(tags("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1", "e2e3", "e2e4")).toEqual(["endgame_technique"]);
  expect(tags(START_FEN, "e2e4", "d2d4", 9.9)).toEqual([]);
});
test("hanging a queen, missing a fork or mate and allowing a mating reply produce precise tags", () => {
  expect(tags("6k1/8/8/3p4/8/8/4Q3/4K3 w - - 0 1", "e2e4", "e2e3")).toContain("hung_piece");
  const fork = cases.find(c => c.id.includes("fork"))!.fen;
  expect(tags(fork, "c4a3", "c4d6")).toContain("missed_tactic");
  expect(tags(fork, "c4d6", "c4d6")).not.toContain("missed_tactic");
  const mate = "7k/8/5KQ1/8/8/8/8/8 w - - 0 1";
  expect(tags(mate, "g6g5", "g6g7", 15, ["missed_mate"])).toEqual(["missed_tactic", "missed_mate"]);
  expect(tags("rnbqkbnr/pppp1ppp/8/4p3/6P1/5P2/PPPPP2P/RNBQKBNR w KQkq - 0 2", "a2a3", "g4g5", 15, [], "d8h4")).toContain("allowed_tactic");
});
test("ignored_threat needs a real probe and disappears when that threat is parried", () => {
  const fen = "3r3k/8/8/3Q4/8/8/8/4K3 w - - 0 1", p = Position.fromStrictFen(fen);
  const flipped = Position.fromStrictFen(fen.replace(" w ", " b ")), threatMove = flipped.legalMoves().find(m => m.uci === "d8d5")!;
  const probes: Probes = { threatBefore: { kind: "before", real: true, threatMove }, threatAfter: { kind: "after", real: false, skipped: "not_requested" } };
  expect(tags(p.fen(), "e1f1", "d5e4", 15, [], undefined, probes)).toContain("ignored_threat");
  expect(tags(p.fen(), "d5e4", "d5e4", 15, [], undefined, probes)).not.toContain("ignored_threat");
  expect(tags(p.fen(), "e1f1", "d5e4")).not.toContain("ignored_threat");
  expect(tags(p.fen(), "e1f1", "d5e4", 15, [], undefined, { ...probes, threatBefore: { ...probes.threatBefore, real: false } })).not.toContain("ignored_threat");
});
test("king_exposed requires at least three distinct enemy attackers and a ten-point loss", () => {
  const fen = "1k6/8/8/2b4q/6n1/8/5PPP/R5K1 w - - 0 20";
  expect(tags(fen, "a1a2", "a1b1")).toContain("king_exposed");
  expect(tags(fen, "a1a2", "a1b1", 9.9)).not.toContain("king_exposed");
  expect(tags(fen.replace("2b4q", "2b5"), "a1a2", "a1b1")).not.toContain("king_exposed");
});
