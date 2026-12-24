import { useEffect, useRef, type ReactNode } from "react";
import { keepCurrentMoveVisible } from "../../hooks/currentMove";
import type { Cell, Row, Token } from "../../state/tree";
import "../../styles/move-tree.css";

/** Extra presentation for a cell (Review classifications). */
export interface CellDecoration { tone?: string; glyph?: string; title?: string; srText?: string }

/**
 * Two-column move table for an analysis tree, Lichess-style: the main line fills the number | White | Black
 * table, and comments and side lines interrupt it in a full-width row with side lines in parentheses.
 * Renders `moveListModel` rows verbatim.
 */
export function TreeMoveTable({ rows, atStart, onSelect, onStart, label, empty, startLabel = "Start", decorate }: {
  rows: Row[]; atStart: boolean; onSelect(path: string[]): void; onStart(): void; label: string; empty?: string; startLabel?: string; decorate?(cell: Cell): CellDecoration | undefined;
}) {
  const scroll = useRef<HTMLDivElement>(null);
  const current = rows.flatMap(row => row.kind === "moves" ? [row.white, row.black] : row.lines.flat().map(t => t.kind === "move" ? t.cell : null)).find(c => c?.current)?.path.join(".") ?? "";
  useEffect(() => { if (scroll.current) keepCurrentMoveVisible(scroll.current); }, [current, rows.length]);
  const accessible = (cell: Cell) => `${cell.number ?? Math.ceil(cell.ply / 2)}. ${(cell.color ?? (cell.ply % 2 ? "w" : "b")) === "w" ? "White" : "Black"} ${cell.san}`;
  const text = (cell: Cell, extra?: CellDecoration) => <>{cell.san}{cell.nags.join("")}{extra?.glyph && <span className="glyph-tile">{extra.glyph}</span>}{cell.hasComment && <span className="sr-only"> (commented)</span>}{extra?.srText && <span className="sr-only"> {extra.srText}</span>}</>;
  const mainCell = (cell: Cell | null) => {
    if (!cell) return <td className="move-empty">…</td>;
    const extra = decorate?.(cell);
    return <td><button type="button" className={`move-cell ${extra?.tone ?? ""}${cell.onPath && !cell.current ? " on-path" : ""}`} aria-label={accessible(cell)} aria-current={cell.current ? "step" : undefined} title={extra?.title} onClick={() => onSelect(cell.path)}>{text(cell, extra)}</button></td>;
  };
  const token = (t: Token, key: number): ReactNode => {
    if (t.kind === "open") return <span key={key} className="variation-paren" aria-hidden="true">(</span>;
    if (t.kind === "close") return <span key={key} className="variation-paren" aria-hidden="true">)</span>;
    if (t.kind === "comment") return <em key={key} className="move-note">{t.text}</em>;
    const extra = decorate?.(t.cell);
    return <button key={key} type="button" className={`variation-move ${extra?.tone ?? ""}${t.cell.onPath && !t.cell.current ? " on-path" : ""}`} aria-label={accessible(t.cell)} aria-current={t.cell.current ? "step" : undefined} title={extra?.title}
      onClick={() => onSelect(t.cell.path)}>{t.label && <span className="variation-number">{t.label}</span>}{text(t.cell, extra)}</button>;
  };
  return <div ref={scroll} className="move-table-scroll" tabIndex={0} aria-label={label}>
    <button type="button" className="move-start" aria-current={atStart ? "step" : undefined} onClick={onStart}>{startLabel}</button>
    {rows.length ? <table className="move-table"><tbody>{rows.map((row, i) => row.kind === "moves"
      ? <tr key={i}><th scope="row">{row.number}</th>{mainCell(row.white)}{mainCell(row.black)}</tr>
      : <tr key={i} className="move-interrupt"><td colSpan={3}>{row.lines.map((line, k) => <div key={k} className={line[0]?.kind === "open" ? "variation-line" : "move-comment-line"}
        {...(line[0]?.kind === "open" ? { role: "group", "aria-label": "Side line" } : {})}>{line.map(token)}</div>)}</td></tr>)}</tbody></table>
      : <p className="empty-state">{empty ?? "No moves yet."}</p>}
  </div>;
}
