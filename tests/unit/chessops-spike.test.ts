import { expect, test } from "bun:test";
import { Chess, isImpossibleCheck, normalizeMove } from "chessops/chess";
import { makeFen, parseFen } from "chessops/fen";
import { makeSan } from "chessops/san";
import { makeUci, parseSquare, parseUci } from "chessops/util";

const chess = (fen: string) => Chess.fromSetup(parseFen(fen).unwrap()).unwrap();

test("spike: castling destinations are rooks; standard UCI is accepted and SAN is conventional", () => {
  const pos = chess("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1");
  expect([...pos.dests(parseSquare("e1"))]).toContain(parseSquare("h1"));
  const move = parseUci("e1g1")!;
  expect(pos.isLegal(move)).toBe(true);
  expect(makeUci(normalizeMove(pos, move))).toBe("e1h1");
  expect(makeSan(pos, move)).toBe("O-O");
});

test("spike: promotion roles are required; en passant obeys king safety", () => {
  const pos = chess("4k3/P7/8/8/8/8/8/4K3 w - - 0 1");
  expect(pos.isLegal(parseUci("a7a8")!)).toBe(false);
  expect(pos.isLegal(parseUci("a7a8n")!)).toBe(true);
  const pinned = chess("k3r3/8/8/3pP3/8/8/8/4K3 w - d6 0 1");
  expect(pinned.isLegal(parseUci("e5d6")!)).toBe(false);
  expect(makeFen(pinned.toSetup()).split(" ")[3]).toBe("-");
});

test("spike: setup errors and impossible-check checks are separate; attack sets include guards", () => {
  const bad = Chess.fromSetup(parseFen("4k3/8/8/8/8/8/4R3/4K3 w - - 0 1").unwrap());
  expect(bad.isErr && bad.error.message).toBe("ERR_OPPOSITE_CHECK");
  const doubleKnight = chess("k7/8/8/8/8/3n1n2/8/4K3 w - - 0 1");
  expect(isImpossibleCheck(doubleKnight)).toBe(true);
  const pos = chess("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1");
  expect([...pos.kingAttackers(parseSquare("e2"), "white", pos.board.occupied)]).toEqual([parseSquare("e1")]);
});

test("spike: library serialization clamps clocks, so wrapper must preserve them explicitly", () => {
  const pos = chess("4k3/8/8/8/8/8/8/4K3 w - - 999 9999");
  expect(pos.halfmoves).toBe(999);
  expect(pos.toSetup().halfmoves).toBe(150);
  expect(parseFen("4k3/8/8/8/8/8/8/4K3 w - - 10000 1").isErr).toBe(true);
});
