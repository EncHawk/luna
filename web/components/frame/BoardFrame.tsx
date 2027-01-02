import { useEffect, useRef, type ReactNode } from "react";
import type { Color, Score } from "../../../shared/types";
import { useCurrentMove } from "../../hooks/currentMove";
import { useStore } from "../../state/store";
import { AppHeader } from "../AppHeader";
import { Icon, TAB_ICONS } from "../Icon";
import { evalLabel } from "../EvalBar";

/**
 * Shared board-page frame (analysis-board pattern). The board is sized by the viewport HEIGHT, with a
 * slim full-height eval bar and info strips; the [eval | board | tools] group is centred. The tools
 * column holds the engine/quiz content (move list = the flexible scroll region), then a single-open
 * tab strip whose open panel shares the column height, then the pinned control bar. On narrow
 * viewports (frame.css container query) the tab strip falls back to a row under the board and opening
 * a tab shrinks the board instead. The page itself never scrolls.
 */
export interface FrameTab { id: string; label: string; content: ReactNode }
export function BoardFrame({ page, title, notice, top, bottom, evalBar, board, tools, controls, tabs, openTab, onOpenTab, label }: {
  page: "analyze" | "review" | "socratic" | "train" | "openings"; title: string; notice?: ReactNode; label: string;
  top: ReactNode; bottom: ReactNode; evalBar: ReactNode; board: ReactNode; tools: ReactNode; controls: ReactNode;
  tabs: FrameTab[]; openTab: string | null; onOpenTab(id: string | null): void;
}) {
  const open = tabs.some(tab => tab.id === openTab) ? openTab : null;
  useEffect(() => { if (!useStore.getState().health) void useStore.getState().refreshHealth(); }, []);
  return <main className={`board-page ${page}-page`} id="main-content" tabIndex={-1}>
    <AppHeader page={page} />
    <h1 className="sr-only">{title}</h1>
    <div className="frame-host">{notice && <div className="frame-notice">{notice}</div>}<div className={`frame${open ? " tab-open" : ""}`}>
      <section className="frame-board" aria-label={label}>
        <div className="frame-strip">{top}</div>
        <div className="frame-stage">{evalBar}<div className="frame-board-shell">{board}</div></div>
        <div className="frame-strip">{bottom}</div>
      </section>
      <section className="frame-tools" aria-label="Tools">
        <div className="frame-tools-body">{tools}</div>
        <UnderTabs tabs={tabs} open={open} onOpen={onOpenTab} />
        <div className="frame-controls">{controls}</div>
      </section>
    </div></div>
  </main>;
}

export function UnderTabs({ tabs, open, onOpen }: { tabs: FrameTab[]; open: string | null; onOpen(id: string | null): void }) {
  return <section className="under-tabs" aria-label="More tools">
    <div className="under-tab-bar">{tabs.map(tab => <button key={tab.id} id={`under-${tab.id}-tab`} aria-expanded={open === tab.id} aria-controls={`under-${tab.id}`}
      onClick={() => onOpen(open === tab.id ? null : tab.id)}>{TAB_ICONS[tab.id] && <Icon name={TAB_ICONS[tab.id]!} />}{tab.label}</button>)}</div>
    {tabs.map(tab => <div key={tab.id} id={`under-${tab.id}`} role="region" aria-labelledby={`under-${tab.id}-tab`} className="under-tab-panel" hidden={open !== tab.id}>{tab.content}</div>)}
  </section>;
}

export function PlayerStrip({ color, name, detail, toMove }: { color: Color; name: string; detail?: ReactNode; toMove?: boolean }) {
  return <div className={`player-strip ${color === "w" ? "white" : "black"}${toMove ? " to-move" : ""}`}>
    <span className="player-dot" aria-hidden="true" /><strong>{name}</strong>{toMove && <span className="sr-only"> to move</span>}<span className="player-detail">{detail}</span>
  </div>;
}

export function EngineHeader({ score, depth, label, toggle, status }: { score: Score | null; depth: number | null; label: string; status?: string | undefined; toggle?: { enabled: boolean; onChange(): void } }) {
  const engine = useStore(s => s.health?.engine.name) ?? "Stockfish";
  return <div className="engine-header">
    {toggle && <button role="switch" className="engine-switch" aria-checked={toggle.enabled} aria-label="Engine analysis" aria-keyshortcuts="E" onClick={toggle.onChange}><span aria-hidden="true" /></button>}
    <strong className="engine-eval" aria-label={`${label}: ${evalLabel(score)}`}>{evalLabel(score)}</strong>
    <span className="engine-meta"><span>{engine}</span><span>{depth === null ? status ?? "" : `Depth ${depth}${status ? ` · ${status}` : ""}`}</span></span>
  </div>;
}

export interface MoveCell { ply: number; san: string; color: Color; fullmove: number; glyph?: string; tone?: string; comment?: string; title?: string; srText?: string }
/** Two-column move table (number | White | Black); comments interrupt the table after their move. */
export function MoveTable({ moves, selectedPly, onSelect, label, empty, startLabel = "Start" }: { moves: MoveCell[]; selectedPly: number; onSelect(ply: number): void; label: string; empty?: string; startLabel?: string }) {
  const scroll = useCurrentMove<HTMLDivElement>(selectedPly);
  const rows: ReactNode[] = [];
  const cell = (move: MoveCell | undefined) => move ? <td><button className={`move-cell ${move.tone ?? ""}`} aria-label={`${move.fullmove}. ${move.color === "w" ? "White" : "Black"} ${move.san}`} aria-current={selectedPly === move.ply ? "step" : undefined} title={move.title} onClick={() => onSelect(move.ply)}>{move.san}{move.glyph}{move.srText && <span className="sr-only"> {move.srText}</span>}</button></td> : <td className="move-empty">…</td>;
  for (let i = 0; i < moves.length;) {
    const first = moves[i]!, white = first.color === "w" ? first : undefined, black = white ? (moves[i + 1]?.color === "b" ? moves[i + 1] : undefined) : first;
    const breakAfterWhite = !!white?.comment && !!black;
    rows.push(<tr key={`m${first.ply}`}><th scope="row">{first.fullmove}</th>{cell(white)}{breakAfterWhite ? <td className="move-empty">…</td> : cell(black)}</tr>);
    if (white?.comment) rows.push(<tr key={`c${white.ply}`} className="move-comment"><td colSpan={3}>{white.comment}</td></tr>);
    if (breakAfterWhite) rows.push(<tr key={`b${black!.ply}`}><th scope="row">{black!.fullmove}</th><td className="move-empty">…</td>{cell(black)}</tr>);
    if (black?.comment) rows.push(<tr key={`c${black.ply}`} className="move-comment"><td colSpan={3}>{black.comment}</td></tr>);
    i += white && black ? 2 : 1;
  }
  return <div ref={scroll} className="move-table-scroll" tabIndex={0} aria-label={label}>
    <button className="move-start" aria-current={selectedPly === 0 ? "step" : undefined} onClick={() => onSelect(0)}>{startLabel}</button>
    {moves.length ? <table className="move-table"><tbody>{rows}</tbody></table> : <p className="empty-state">{empty ?? "No moves yet."}</p>}
  </div>;
}
/** Derive move-table cells from a starting FEN and SAN list. */
export function cellsFrom(initialFen: string, sans: string[]): MoveCell[] {
  const [, turn = "w", , , , full = "1"] = initialFen.split(" ");
  let color = turn as Color, fullmove = Number(full) || 1;
  return sans.map((san, index) => { const cell = { ply: index + 1, san, color, fullmove }; if (color === "b") fullmove++; color = color === "w" ? "b" : "w"; return cell; });
}

/** Numbered SAN text ("1. e4 e5 2. Nf3"), starting with "1..." when Black moves first. */
export function formatMoves(initialFen: string, sans: string[]) {
  return cellsFrom(initialFen, sans).map((cell, index) => cell.color === "w" ? `${cell.fullmove}. ${cell.san}` : index === 0 ? `${cell.fullmove}... ${cell.san}` : cell.san).join(" ");
}

export function ControlBar({ nav, onFlip, menu }: { nav?: { first(): void; prev(): void; next(): void; last(): void; canPrev: boolean; canNext: boolean; /** Defaults to canNext. */ canLast?: boolean }; onFlip(): void; menu: ReactNode }) {
  const details = useRef<HTMLDetailsElement>(null);
  useEffect(() => {
    const close = (event: MouseEvent) => { if (details.current?.open && !details.current.contains(event.target as Node)) details.current.open = false; };
    document.addEventListener("click", close); return () => document.removeEventListener("click", close);
  }, []);
  return <div className="control-bar" role="toolbar" aria-label="Board controls">
    {nav && <><button onClick={nav.first} disabled={!nav.canPrev} aria-label="First move" aria-keyshortcuts="ArrowUp"><Icon name="first" /></button>
      <button onClick={nav.prev} disabled={!nav.canPrev} aria-label="Previous move" aria-keyshortcuts="ArrowLeft"><Icon name="prev" /></button>
      <button onClick={nav.next} disabled={!nav.canNext} aria-label="Next move" aria-keyshortcuts="ArrowRight"><Icon name="next" /></button>
      <button onClick={nav.last} disabled={!(nav.canLast ?? nav.canNext)} aria-label="Last move" aria-keyshortcuts="ArrowDown"><Icon name="last" /></button></>}
    <button data-flip-board aria-keyshortcuts="F" onClick={onFlip}><Icon name="flip" />Flip</button>
    <details ref={details} className="frame-menu"><summary aria-label="More actions"><Icon name="more" /></summary>
      <div className="frame-menu-list" onClick={event => { if ((event.target as HTMLElement).closest("button, a")) details.current!.open = false; }}>{menu}</div></details>
  </div>;
}
