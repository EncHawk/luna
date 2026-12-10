import type { Color, Fact, FactInput, Square } from "../../shared/types";
import { Position } from "../chess/position";

export const fact = (input: FactInput): Fact => ({ ...input, id: "" });
export const sideName = (side: Color) => side === "w" ? "White" : "Black";
export function forTurn(position: Position, side: Color): Position | null {
  if (position.turn === side) return position;
  const fields = position.fen().split(" "); fields[1] = side; fields[3] = "-";
  try { return Position.fromStrictFen(fields.join(" ")); } catch { return null; }
}
export function renderPieceList(position: Position): Record<Color, string[]> {
  const result: Record<Color, string[]> = { w: [], b: [] };
  for (const p of position.pieces()) result[p.color].push(`${p.type.toUpperCase()}${p.square}`);
  return result;
}
export function pieceLabels(position: Position, squares: Square[]): string[] {
  return squares.flatMap(sq => { const p = position.pieces().find(p => p.square === sq); return p ? [`${p.type.toUpperCase()}${sq}`] : []; });
}
