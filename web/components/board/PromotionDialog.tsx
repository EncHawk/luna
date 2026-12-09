import { useEffect, useRef } from "react";
import type { Color, Move } from "../../../shared/types";
import { Piece, pieceNames } from "./Piece";

export function PromotionDialog({ moves, color, onChoose }: { moves: Move[]; color: Color; onChoose: (move?: Move) => void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const previous = document.activeElement as HTMLElement | null;
    dialog.current?.showModal();
    return () => { dialog.current?.close(); previous?.focus(); };
  }, []);
  return <dialog ref={dialog} onCancel={e => { e.preventDefault(); onChoose(); }} aria-labelledby="promotion-title">
    <h2 id="promotion-title">Promote your pawn</h2>
    <p>Choose a piece for {moves[0]?.to}.</p>
    <div className="promotion-choices">{moves.map(move => <button key={move.uci} onClick={() => onChoose(move)} aria-label={`Promote to ${pieceNames[move.promotion!]}`}>
      <svg viewBox="0 0 100 100" aria-hidden="true"><Piece letter={color === "w" ? move.promotion!.toUpperCase() : move.promotion!} x={0} y={0} /></svg>
      {pieceNames[move.promotion!]}
    </button>)}</div>
    <button onClick={() => onChoose()}>Cancel</button>
  </dialog>;
}
