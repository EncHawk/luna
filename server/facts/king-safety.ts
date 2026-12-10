import type { Fact, Square } from "../../shared/types";
import { attackers, distance, file, opposite, rank, squareAt } from "../chess/attacks";
import type { Position } from "../chess/position";
import { fact, sideName } from "./common";

export function kingSafetyFacts(position: Position): Fact[] {
  const board = position.pieces();
  return (["w", "b"] as const).map(side => {
    const king = board.find(p => p.color === side && p.type === "k")!, forward = side === "w" ? 1 : -1;
    const front = [-1, 0, 1].flatMap(dx => squareAt(file(king.square) + dx, rank(king.square) + forward) ?? []);
    const farFront = [-1, 0, 1].flatMap(dx => squareAt(file(king.square) + dx, rank(king.square) + 2 * forward) ?? []);
    const zone: Square[] = [];
    for (let x = 0; x < 8; x++) for (let y = 0; y < 8; y++) { const sq = squareAt(x, y)!; if (distance(sq, king.square) === 1 || farFront.includes(sq)) zone.push(sq); }
    const shield = board.filter(p => p.color === side && p.type === "p" && front.includes(p.square)).map(p => p.square);
    const openFiles: { file: string; kind: "open" | "half_open" }[] = [];
    for (const dx of [-1, 0, 1]) {
      const x = file(king.square) + dx; if (x < 0 || x > 7) continue;
      const pawns = board.filter(p => p.type === "p" && file(p.square) === x);
      if (!pawns.some(p => p.color === side)) openFiles.push({ file: "abcdefgh"[x]!, kind: pawns.length ? "half_open" : "open" });
    }
    const enemies = [...new Set(zone.flatMap(sq => attackers(board, sq, opposite(side))))].sort();
    // Current geometry cannot prove castling history; this flag means castled king placement.
    const castled = ["c1", "g1", "c8", "g8"].includes(king.square) && rank(king.square) === (side === "w" ? 0 : 7);
    return fact({ type: "king_safety", side, squares: [king.square, ...shield, ...enemies], pieces: [`K${king.square}`], salience: Math.min(60, 20 + 10 * enemies.length),
      data: { king: king.square, shield, openFiles, attackers: enemies, castled }, text: `${sideName(side)} king on ${king.square} has ${shield.length} shield pawns and ${enemies.length} enemy attackers in its zone.` });
  });
}
