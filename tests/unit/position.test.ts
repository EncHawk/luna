import { expect, test } from "bun:test";
import { Position } from "../../server/chess/position";
import { FenError } from "../../shared/errors";
import { START_FEN } from "../../shared/constants";
import { positionViewSchema } from "../../shared/schemas";
import corpus from "../fixtures/positions.json";

for (const row of corpus) test(`FEN corpus: ${row.name}`, () => {
  if ("reason" in row) {
    try { Position.importFen(row.input); throw new Error("Expected invalid FEN"); }
    catch (error) {
      expect(error).toBeInstanceOf(FenError);
      expect((error as FenError).details).toMatchObject({ reason: row.reason, ...("rank" in row ? { rank: row.rank } : {}) });
    }
  } else {
    const { position, warnings } = Position.importFen(row.input);
    expect(position.fen()).toBe(row.fen!);
    expect(warnings.map(w => w.code)).toEqual(row.warnings!);
    if ("status" in row) expect(position.view().status).toMatchObject(row.status!);
    expect(positionViewSchema.safeParse(position.view()).success).toBe(true);
    expect(Position.fromStrictFen(position.fen()).fen()).toBe(position.fen());
  }
});

test("immutable play, board, SAN, material and deterministic legal moves", () => {
  const start = Position.fromFen(START_FEN);
  const next = start.play("e2e4");
  expect(start.fen()).toBe(START_FEN);
  expect(start.legalMoves()).toHaveLength(20);
  expect(start.board()).toHaveLength(64);
  expect(start.view().board[0]).toBe("rnbqkbnr");
  expect(start.view().board[7]).toBe("RNBQKBNR");
  expect(start.material()).toMatchObject({ white: 39, black: 39, balance: 0, counts: { w: { p: 8, k: 1 } } });
  expect(next.fen()).toBe("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1");
  expect(() => start.play("e2e5")).toThrow("not legal");
  const board = start.board(); board[0] = null;
  expect(start.board()[0]).not.toBeNull();
});

test("standard UCI castling moves the rook and never captures it", () => {
  const pos = Position.fromFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1");
  expect(pos.legalMoves().find(m => m.uci === "e1g1")).toMatchObject({ san: "O-O", flags: ["castle"] });
  expect(pos.play("e1g1").fen()).toBe("r3k2r/8/8/8/8/8/8/R4RK1 b kq - 1 1");
  expect(pos.play("e1c1").view().board[7]).toBe("..KR...R");
  expect(pos.play("e1g1").play("e8c8").view().board[0]).toBe("..kr...r");
  expect(() => pos.play("e1h1")).toThrow("not legal");
  const attacked = Position.fromFen("k4r2/8/8/8/8/8/8/4K2R w K - 0 1");
  expect(attacked.legalMoves().some(m => m.flags.includes("castle"))).toBe(false);
});

test("en passant removes the passed pawn and is forbidden when it exposes check", () => {
  const pos = Position.fromFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1");
  expect(pos.legalMoves().find(m => m.uci === "e5d6")).toMatchObject({ san: "exd6", captured: "p", flags: ["capture", "enPassant"] });
  expect(pos.play("e5d6").fen()).toBe("4k3/8/3P4/8/8/8/8/4K3 b - - 0 1");
  const pinned = Position.fromFen("k3r3/8/8/3pP3/8/8/8/4K3 w - d6 0 1");
  expect(() => pinned.play("e5d6")).toThrow("not legal");
});

test("all four promotions and capture promotions have explicit metadata", () => {
  const pos = Position.fromFen("1r2k3/P7/8/8/8/8/8/4K3 w - - 0 1");
  for (const type of ["q", "r", "b", "n"] as const) {
    expect(pos.legalMoves().find(m => m.uci === `a7a8${type}`)?.promotion).toBe(type);
    expect(pos.legalMoves().find(m => m.uci === `a7b8${type}`)).toMatchObject({ captured: "r", promotion: type });
    expect(pos.play(`a7b8${type}`).view().board[0]![1]).toBe(type.toUpperCase());
  }
  expect(() => pos.play("a7a8")).toThrow("not legal");
});

test("mate flags, check status, and no moves after checkmate", () => {
  const mate = Position.fromFen(START_FEN).play("f2f3").play("e7e5").play("g2g4");
  expect(mate.legalMoves().find(m => m.uci === "d8h4")).toMatchObject({ san: "Qh4#", flags: ["check", "mate"] });
  const end = mate.play("d8h4");
  expect(end.status().checkmate).toBe(true);
  expect(end.legalMoves()).toHaveLength(0);
});

test("attackers and guards exclude x-rays and include pinned pieces", () => {
  const pos = Position.fromFen("k3r3/8/8/8/8/8/4R3/4K3 w - - 0 1");
  expect(pos.defenders("e2")).toEqual(["e1"]);
  expect(pos.attackers("e2", "b")).toEqual(["e8"]);
  expect(pos.attackers("e1", "b")).toEqual([]);
  expect(pos.attackers("d2", "w")).toEqual(["e1", "e2"]);
  expect(pos.defenders("a3")).toEqual([]);
});

function perft(pos: Position, depth: number): number {
  if (depth === 1) return pos.legalMoves().length;
  return pos.legalMoves().reduce((sum, m) => sum + perft(pos.play(m.uci), depth - 1), 0);
}
test("known perft counts for start and castling-rich Kiwipete", () => {
  expect(perft(Position.fromFen(START_FEN), 3)).toBe(8902);
  expect(perft(Position.fromFen("r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"), 2)).toBe(2039);
});

test("strict FEN rejects field gaps and soft repairs; loose import repairs", () => {
  for (const fen of ["startpos", START_FEN.split(" ")[0]!, "4k3/8/8/8/8/8/8/4K3 w K - 0 1", "4k3/8/8/8/8/8/8/4K3 w - z9 0 1", "4k3/8/8/8/8/8/8/4K3 w - - 0 0"]) expect(() => Position.fromStrictFen(fen)).toThrow(FenError);
});

test("moves preserve supported counters and reject overflow without changing the source", () => {
  const pos = Position.fromFen("4k3/8/8/8/8/8/8/4K3 b - - 0 9007199254740991");
  expect(() => pos.play("e8d8")).toThrow("counter range");
  expect(pos.fen()).toEndWith("0 9007199254740991");
  const clock = Position.fromFen("4k3/8/8/8/8/8/4P3/4K3 w - - 9007199254740991 1");
  expect(() => clock.play("e1d1")).toThrow("counter range");
  expect(clock.play("e2e4").fen()).toEndWith("0 1");
});
