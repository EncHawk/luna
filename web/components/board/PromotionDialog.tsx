import { useEffect, useRef } from "react";
import type { Color, Move } from "../../../shared/types";
import { Piece, pieceNames } from "./Piece";
import { squareToCoordinates } from "./useBoardInput";

const ORDER = "qnrb";
/** Choices stack from the promotion square toward the board centre, queen first. Percentages of the board. */
export function promotionLayout(moves: Move[], orientation: Color) {
  const sorted = [...moves].sort((a, b) => ORDER.indexOf(a.promotion ?? "") - ORDER.indexOf(b.promotion ?? ""));
  const target = sorted[0] ? squareToCoordinates(sorted[0].to, orientation) : { x: 0, y: 0 };
  const step = target.y === 0 ? 100 : -100;
  return sorted.map((move, i) => ({ move, left: target.x / 8, top: (target.y + step * i) / 8 }));
}

/**
 * Promotion picker drawn over the board, Lichess-style. It behaves as a small modal: focus moves to the
 * queen, Tab/arrow keys cycle the choices, Escape or a click outside cancels, and keys never reach the
 * page shortcuts while it is open.
 */
export function PromotionDialog({ moves, color, orientation = "w", onChoose }: { moves: Move[]; color: Color; orientation?: Color; onChoose: (move?: Move) => void }) {
  const layer = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    layer.current?.querySelector<HTMLButtonElement>("button")?.focus();
    return () => { if (previous?.isConnected) previous.focus(); };
  }, []);
  const choices = promotionLayout(moves, orientation);
  return <div ref={layer} className="promotion-picker" role="dialog" aria-modal="true" aria-label={`Promote your pawn on ${moves[0]?.to ?? ""}`}
    onPointerDown={e => { e.stopPropagation(); if (e.target === e.currentTarget) onChoose(); }}
    onContextMenu={e => e.preventDefault()}
    onKeyDown={e => {
      e.stopPropagation();
      const buttons = [...layer.current?.querySelectorAll<HTMLButtonElement>("button") ?? []];
      const index = buttons.indexOf(document.activeElement as HTMLButtonElement);
      if (e.key === "Escape") { e.preventDefault(); onChoose(); return; }
      const delta = e.key === "ArrowDown" || e.key === "ArrowRight" || e.key === "Tab" && !e.shiftKey ? 1 : e.key === "ArrowUp" || e.key === "ArrowLeft" || e.key === "Tab" ? -1 : 0;
      if (delta && buttons.length) { e.preventDefault(); buttons[(index + delta + buttons.length) % buttons.length]!.focus(); }
    }}>
    {choices.map(({ move, left, top }) => <button key={move.uci} type="button" className="promotion-choice" style={{ left: `${left}%`, top: `${top}%` }}
      onClick={() => onChoose(move)} aria-label={`Promote to ${pieceNames[move.promotion!]}`} title={pieceNames[move.promotion!]}>
      <svg viewBox="0 0 100 100" aria-hidden="true"><Piece letter={color === "w" ? move.promotion!.toUpperCase() : move.promotion!} x={0} y={0} /></svg>
    </button>)}
  </div>;
}
