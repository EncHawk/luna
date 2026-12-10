import { classifyMove } from "../../server/facts/classify";
import { materialAlongPv } from "../../server/chess/material";
import { expect, test } from "bun:test";
import { START_FEN } from "../../shared/constants";
import type { Fact } from "../../shared/types";
import { Position } from "../../server/chess/position";
import { attacks, attackers } from "../../server/chess/attacks";
import { captureGains } from "../../server/chess/see";
import { computeFacts, computeMoveFacts, rankFacts } from "../../server/facts";
import { hangingFacts, trappedFacts } from "../../server/facts/hanging";
import { lineFacts, moveTactics } from "../../server/facts/tactics";
import { kingSafetyFacts } from "../../server/facts/king-safety";
import { structureFacts } from "../../server/facts/structure";
import cases from "../fixtures/evidence-cases.json";
const pos = (id: string) => Position.fromStrictFen(cases.find(c => c.id.includes(id))!.fen);
type FactData = { [T in Fact["type"]]: Extract<Fact, { type: T }>["data"] };
const data = <T extends Fact["type"]>(facts: Fact[], type: T): FactData[T][] => facts.filter(f => f.type === type).map(f => f.data) as FactData[T][];

test("attack maps match Position for every square, including pinned defenders and blocked rays", () => {
  for (const c of cases) {
    const p = Position.fromStrictFen(c.fen);
    for (const x of "abcdefgh") for (const y of "12345678") for (const side of ["w", "b"] as const) {
      const sq = `${x}${y}` as Parameters<typeof p.attackers>[0];
      expect(attackers(p.pieces(), sq, side)).toEqual(p.attackers(sq, side).sort());
    }
  }
  const pinned = pos("absolute-pin");
  expect(attacks(pinned.pieces(), "e2", "f4")).toBe(true);
  expect(attacks(pinned.pieces(), "e8", "e1")).toBe(false);
});

test.each([
  ["4k3/8/8/3q4/4P3/8/8/4K3 w - - 0 1", "e4d5", 9],
  ["3r2k1/8/8/3p4/4Q3/8/8/4K3 w - - 0 1", "e4d5", -8],
  ["3rk3/8/8/3p4/4P3/8/8/3RK3 w - - 0 1", "e4d5", 1],
  ["4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1", "e5d6", 1],
  ["4k3/P7/8/8/8/8/8/4K3 w - - 0 1", "a7a8q", 8],
  ["1r2k3/P7/8/8/8/8/8/4K3 w - - 0 1", "a7b8q", 13],
  ["6k1/8/8/3p4/8/8/4Q3/4K3 w - - 0 1", "e2e4", -9],
  ["4k3/8/3p4/4r3/5P2/8/8/4K3 w - - 0 1", "f4e5", 4],
  ["3r2k1/8/8/3pP3/8/8/8/4K3 w - d6 0 1", "e5d6", 0],
  ["5k2/8/5n2/3p4/4P3/8/8/K4R2 w - - 0 1", "e4d5", 1],
  ["7k/8/8/8/8/R7/1p6/b6K w - - 0 1", "a3a1", -10],
  ["1r2k3/P7/8/8/8/8/8/4K3 w - - 0 1", "a7a8q", -1],
])("SEE %s %s = %i pawns", (fen, move, expected) => {
  const p = Position.fromStrictFen(fen); expect(p.see(move)).toBe(expected); expect(p.fen()).toBe(fen);
});
test("SEE excludes pinned recapturers, unsafe king captures and illegal initial moves", () => {
  const p = Position.fromStrictFen("4k3/4r3/8/2p1q3/3P4/8/8/K3R3 w - - 0 1");
  expect(p.see("d4e5")).toBe(9);
  const king = Position.fromStrictFen("4k3/4p3/8/8/8/8/4Q3/K3R3 w - - 0 1");
  expect(king.see("e2e7")).toBe(1);
  expect(() => pos("absolute-pin").see("e2f4")).toThrow();
  const pinned = Position.fromStrictFen("4k3/4n3/8/3P4/8/8/8/K3R3 w - - 0 1");
  expect(captureGains(pinned.pieces(), "d5")).toEqual([]);
});
test("hanging needs a legal profitable capture or no geometric defender", () => {
  const p = Position.fromStrictFen("3rk3/8/8/3p4/4Q3/8/8/4K3 b - - 0 1");
  expect(data(hangingFacts(p), "hanging").find(f => f.square === "e4")?.seeGain).toBe(9);
  expect(hangingFacts(Position.fromFen(START_FEN))).toEqual([]);
  const safe = Position.fromStrictFen("4k3/8/8/3p4/4P3/5P2/8/4K3 w - - 0 1");
  expect(data(hangingFacts(safe), "hanging").some(f => f.square === "e4")).toBe(false);
});
test("absolute and relative pins and skewers have precise front/back targets", () => {
  expect(data(lineFacts(pos("absolute-pin")), "pin")).toContainEqual({ pinner: "e8", pinned: "e2", target: "e1", absolute: true });
  expect(data(lineFacts(pos("relative-pin")), "pin")).toContainEqual({ pinner: "a2", pinned: "d2", target: "h2", absolute: false });
  expect(data(lineFacts(pos("skewer")), "skewer")).toContainEqual({ attacker: "a2", front: "d2", back: "h2" });
  expect(lineFacts(Position.fromFen(START_FEN))).toEqual([]);
});
test("forks require legal moves, valuable targets and a safe forker", () => {
  const forks = data(moveTactics(pos("fork")), "fork");
  expect(forks.find(f => f.move.uci === "c4d6")?.targets).toEqual(["b7", "f7", "e8"]);
  expect(data(moveTactics(Position.fromFen(START_FEN)), "fork")).toEqual([]);
  const unsafe = Position.fromStrictFen("4k3/1qp2r2/8/8/2N5/8/8/4K3 w - - 0 1");
  expect(data(moveTactics(unsafe), "fork").some(f => f.move.uci === "c4d6")).toBe(false);
});
test("discovered attacks and mate-in-one facts are produced only by legal moves", () => {
  expect(data(moveTactics(pos("discovered")), "discovered").some(f => f.move.uci === "e2b5" && f.slider === "e1" && f.target === "e8" && f.isCheck)).toBe(true);
  expect(data(moveTactics(Position.fromFen(START_FEN)), "discovered")).toEqual([]);
  const p = Position.fromStrictFen("7k/8/5KQ1/8/8/8/8/8 w - - 0 1");
  expect(data(moveTactics(p), "mate_threat").some(f => f.move.san === "Qg7#")).toBe(true);
  expect(data(moveTactics(Position.fromFen(START_FEN)), "mate_threat")).toEqual([]);
});
test("trapped pieces have no material-safe reachable square", () => {
  expect(data(trappedFacts(pos("trapped")), "trapped")).toContainEqual({ square: "a8", piece: "n", escapes: [] });
  expect(trappedFacts(Position.fromFen(START_FEN))).toEqual([]);
});
test("pawn structure, outposts and passed races have positive and negative cases", () => {
  const structure = structureFacts(pos("pawn-structure"));
  expect(data(structure, "pawn_structure")).toContainEqual({ type: "doubled", squares: ["a3", "a4"] });
  expect(data(structure, "pawn_structure")).toContainEqual({ type: "protected_passed", squares: ["c5"] });
  expect(data(structure, "pawn_structure")).toContainEqual({ type: "isolated", squares: ["a3"] });
  expect(data(structure, "pawn_structure")).toContainEqual({ type: "islands", squares: ["a3", "a4", "d4", "c5"], count: 2 });
  expect(data(structure, "passed_race").find(f => f.pawn === "c5")).toEqual({ pawn: "c5", distance: 3, kingDistances: { w: 7, b: 2 } });
  expect(data(structureFacts(pos("outpost")), "activity")).toContainEqual({ piece: "n", square: "d5", kind: "outpost" });
  const start = structureFacts(Position.fromFen(START_FEN));
  expect(data(start, "pawn_structure").filter(f => f.type !== "islands")).toEqual([]);
  expect(data(start, "activity")).toEqual([]); expect(data(start, "passed_race")).toEqual([]);
  expect(data(start, "development")[0]!.undeveloped).toHaveLength(4);
  expect(data(structureFacts(pos("outpost")), "development")).toEqual([]);
});
test("rook activity, outpost challenges and king shields are computed from geometry", () => {
  const rook = Position.fromStrictFen("4k3/R6p/8/8/8/8/8/4K3 w - - 0 20");
  expect(data(structureFacts(rook), "activity")).toEqual([{ piece: "r", square: "a7", kind: "open_file" }, { piece: "r", square: "a7", kind: "seventh_rank" }]);
  const challenged = Position.fromStrictFen("4k3/2p5/8/3N4/2P5/8/8/4K3 w - - 0 13");
  expect(data(structureFacts(challenged), "activity")).toEqual([]);
  expect(data(kingSafetyFacts(pos("king-shield")), "king_safety")[0]).toMatchObject({ shield: ["f2", "g2", "h2"], attackers: [], castled: true });
  expect(data(kingSafetyFacts(pos("in-check")), "king_safety")[0]).toMatchObject({ shield: [], attackers: ["e8"], castled: false });
});
test("move facts track destination exposure, new hanging pieces and discovered checks", () => {
  const p = Position.fromStrictFen("6k1/8/8/3p4/8/8/4Q3/4K3 w - - 0 1"), move = p.legalMoves().find(m => m.uci === "e2e4")!;
  expect(computeMoveFacts(p, move)).toMatchObject({ seeAtDestination: -9, leavesHanging: ["e4"], parriesThreat: false });
  const discovered = pos("discovered"), check = discovered.legalMoves().find(m => m.uci === "e2b5")!;
  expect(computeMoveFacts(discovered, check).discoversAttack.some(f => f.type === "discovered" && f.data.isCheck)).toBe(true);
});
test("facts are engine-independent and ranking is stable, deduplicated and bounded", () => {
  const p = Position.fromFen(START_FEN), facts = computeFacts(p);
  expect(data(facts, "material")).toEqual([{ balance: 0, imbalance: [] }, { balance: 0, imbalance: [] }]);
  expect(rankFacts([...facts, ...facts], 3)).toEqual(rankFacts([...facts].reverse(), 3));
  expect(rankFacts(facts, 3)).toHaveLength(3);
});

test("material along a sacrifice PV records the dip and recovery in White pawn units", () => {
  const p = Position.fromStrictFen("3r2k1/8/8/3p4/4Q3/8/8/3R2K1 w - - 0 1");
  expect(materialAlongPv(p, ["e4d5", "d8d5", "d1d5"])).toEqual([9, 0, 5]);
  expect(p.material().balance).toBe(8);
});

test("packet classification keeps exact loss boundaries and best/only-move precedence", () => {
  for (const [loss, expected] of [[0.5, "best"], [0.6, "good"], [4.9, "good"], [5, "inaccuracy"], [9.9, "inaccuracy"], [10, "mistake"], [14.9, "mistake"], [15, "blunder"]] as const) expect(classifyMove(loss, false, false)).toBe(expected);
  expect(classifyMove(30, true, false)).toBe("best"); expect(classifyMove(0, true, true)).toBe("only_move");
});
