import type { Color, Piece, Square } from "../../shared/types";

export type LocatedPiece = Piece & { square: Square };
export const opposite = (side: Color): Color => side === "w" ? "b" : "w";
export const file = (sq: Square) => sq.charCodeAt(0) - 97;
export const rank = (sq: Square) => Number(sq[1]) - 1;
export const squareAt = (x: number, y: number): Square | undefined => x >= 0 && x < 8 && y >= 0 && y < 8 ? `${"abcdefgh"[x]}${y + 1}` as Square : undefined;
export const distance = (a: Square, b: Square) => Math.max(Math.abs(file(a) - file(b)), Math.abs(rank(a) - rank(b)));

// Geometric attacks include pinned defenders; legal exchange captures are filtered by SEE.
export function attacks(pieces: readonly LocatedPiece[], from: Square, to: Square): boolean {
  const piece = pieces.find(p => p.square === from);
  if (!piece || from === to) return false;
  const dx = file(to) - file(from), dy = rank(to) - rank(from), x = Math.abs(dx), y = Math.abs(dy);
  if (piece.type === "p") return x === 1 && dy === (piece.color === "w" ? 1 : -1);
  if (piece.type === "n") return x * y === 2;
  if (piece.type === "k") return Math.max(x, y) === 1;
  if (!(piece.type !== "b" && (dx === 0 || dy === 0) || piece.type !== "r" && x === y)) return false;
  for (let i = 1; i < Math.max(x, y); i++) {
    const sq = squareAt(file(from) + Math.sign(dx) * i, rank(from) + Math.sign(dy) * i);
    if (pieces.some(p => p.square === sq)) return false;
  }
  return true;
}
export function attackers(pieces: readonly LocatedPiece[], target: Square, side: Color): Square[] {
  return pieces.filter(p => p.color === side && attacks(pieces, p.square, target)).map(p => p.square).sort();
}
export function kingSafe(pieces: readonly LocatedPiece[], side: Color): boolean {
  const king = pieces.find(p => p.type === "k" && p.color === side);
  return !!king && !attackers(pieces, king.square, opposite(side)).length;
}
