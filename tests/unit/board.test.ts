import { expect, test } from "bun:test";
import { coordinatesToSquare, movesBetween, squareToCoordinates } from "../../web/components/board/useBoardInput";
import { Position } from "../../server/chess/position";
import type { Square } from "../../shared/types";

test("every rendered square round-trips in either orientation", () => {
  for (const orientation of ["w", "b"] as const) {
    for (const file of "abcdefgh") for (let rank = 1; rank <= 8; rank++) {
      const square = `${file}${rank}` as Square;
      const { x, y } = squareToCoordinates(square, orientation);
      expect(coordinatesToSquare(x + 50, y + 50, orientation)).toBe(square);
    }
    for (const [x, y] of [[-1, 0], [0, -1], [800, 0], [0, 800]]) expect(coordinatesToSquare(x!, y!, orientation)).toBeNull();
  }
  expect(squareToCoordinates("a8", "w")).toEqual({ x: 0, y: 0 });
  expect(squareToCoordinates("h1", "b")).toEqual({ x: 0, y: 0 });
});

test("promotion choice uses only server-supplied legal move metadata", () => {
  const legal = Position.fromFen("4k3/P7/8/8/8/8/8/4K3 w - - 0 1").legalMoves();
  expect(movesBetween(legal, "a7", "a8").map(m => m.promotion).sort()).toEqual(["b", "n", "q", "r"]);
  expect(movesBetween(legal, "a7", "b8")).toEqual([]);
});
