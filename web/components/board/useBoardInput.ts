import { useEffect, useRef, useState } from "react";
import type { Color, Move, Square } from "../../../shared/types";

export function squareToCoordinates(square: Square, orientation: Color): { x: number; y: number } {
  const file = square.charCodeAt(0) - 97, rank = Number(square[1]) - 1;
  return { x: (orientation === "w" ? file : 7 - file) * 100, y: (orientation === "w" ? 7 - rank : rank) * 100 };
}
export function coordinatesToSquare(x: number, y: number, orientation: Color): Square | null {
  if (x < 0 || y < 0 || x >= 800 || y >= 800) return null;
  const file = Math.floor(x / 100), rank = Math.floor(y / 100);
  return `${String.fromCharCode(97 + (orientation === "w" ? file : 7 - file))}${orientation === "w" ? 8 - rank : rank + 1}` as Square;
}
/** Maps a pointer position to the 800x800 board space of an element's bounding box. */
export function clientToBoard(clientX: number, clientY: number, bounds: { left: number; top: number; width: number; height: number }) {
  return { x: (clientX - bounds.left) * 800 / bounds.width, y: (clientY - bounds.top) * 800 / bounds.height };
}
export function movesBetween(moves: Move[], from: Square, to: Square): Move[] {
  return moves.filter(move => move.from === from && move.to === to);
}
export function useBoardInput(legalMoves: Move[], onMove: (uci: string) => void) {
  const [selected, setSelected] = useState<Square | null>(null);
  const [promotion, setPromotion] = useState<Move[]>([]);
  const pointerFrom = useRef<Square | null>(null);
  const dragged = useRef(false);
  useEffect(() => {
    setSelected(null); setPromotion([]); pointerFrom.current = null; dragged.current = false;
  }, [legalMoves]);
  function choose(from: Square, to: Square) {
    const candidates = movesBetween(legalMoves, from, to);
    if (candidates.length === 0) return false;
    if (candidates.some(m => m.promotion)) setPromotion(candidates);
    else onMove(candidates[0]!.uci);
    setSelected(null);
    return true;
  }
  return {
    selected, promotion, pointerFrom, dragged,
    activate(square: Square) {
      if (selected && choose(selected, square)) return;
      setSelected(selected === square ? null : legalMoves.some(move => move.from === square) ? square : null);
    },
    drop(from: Square, to: Square) { choose(from, to); },
    promote(move?: Move) { setPromotion([]); if (move) onMove(move.uci); },
  };
}
