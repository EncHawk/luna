import { Icon } from "../Icon";
import { useBoardPrefs } from "../board/prefs";
import { useEffect, useRef } from "react";
import type { OpeningStarter } from "../../../shared/prep";
import { formatMoves } from "../frame/BoardFrame";
import { Piece, pieceNames } from "../board/Piece";
import { START_FEN } from "../../../shared/constants";

function CardBoard({ board }: { board: string[] }) {
  const { theme } = useBoardPrefs();
  return <svg className="opening-card-board" data-board-theme={theme} viewBox="0 0 800 800" aria-hidden="true">{board.flatMap((rank, row) => [...rank].map((letter, file) => <g key={`${row}-${file}`}>
    <rect x={file * 100} y={row * 100} width={100} height={100} className={(row + file) % 2 ? "square-dark" : "square-light"} />
    {pieceNames[letter.toLowerCase()] && <Piece letter={letter} x={file * 100} y={row * 100} />}
  </g>))}</svg>;
}
export function OpeningPicker({ open, starters, disabled, onPick, onClose }: { open: boolean; starters: OpeningStarter[]; disabled: boolean; onPick(label: string): void; onClose(): void }) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => { if (open && !dialog.current?.open) dialog.current?.showModal(); else if (!open) dialog.current?.close(); }, [open]);
  return <dialog ref={dialog} className="opening-picker" onClose={onClose} aria-labelledby="opening-picker-title">
    <div className="panel-heading"><h2 id="opening-picker-title">Choose an opening</h2><button type="button" onClick={onClose} aria-label="Close opening picker"><Icon name="close" /></button></div>
    {!starters.length && <p role="status">Loading openings…</p>}
    {(["w", "b"] as const).map(side => <section key={side}><h3>{side === "w" ? "You play White" : "You play Black"}</h3>
      <div className="opening-cards">{starters.filter(item => item.side === side).map(item => <button type="button" className="opening-card" key={item.label} disabled={disabled} onClick={() => onPick(item.label)}>
        <CardBoard board={item.board} /><strong>{item.label}</strong><span>{formatMoves(START_FEN, item.sans)}</span>
      </button>)}</div>
    </section>)}
  </dialog>;
}
