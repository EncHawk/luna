import "../styles/eval-graph.css";
import { useEffect, useId, useRef, useState, type KeyboardEvent, type PointerEvent } from "react";
import type { AnalysisResult, Classification, ReviewPly } from "../../shared/types";

/** Default drawing size, used for server rendering and before the container is measured. */
export const GRAPH_SIZE = { width: 600, height: 120 };
/** Inner padding so edge dots and their 12px hit areas are not clipped. */
export const GRAPH_PAD = 6;
const HIT_RADIUS = 6;

export const GLYPHS: Record<Classification, string> = { best: "", good: "", inaccuracy: "?!", mistake: "?", blunder: "??", only_move: "!" };
const NAMES: Record<Classification, string> = { best: "Best", good: "Good", inaccuracy: "Inaccuracy", mistake: "Mistake", blunder: "Blunder", only_move: "Only move" };
const MARKED = new Set<Classification>(["inaccuracy", "mistake", "blunder"]);

export interface GraphPoint { ply: number; x: number; y: number; white: number; move: ReviewPly }

/** White's winning chances after a reviewed ply. `winAfter` is stored from the mover's point of view. */
export function whiteAfter(p: Pick<ReviewPly, "color" | "winAfter">) { return p.color === "w" ? p.winAfter : 100 - p.winAfter; }
function whiteBefore(p: Pick<ReviewPly, "color" | "winBefore">) { return p.color === "w" ? p.winBefore : 100 - p.winBefore; }

export function plyX(ply: number, total: number, width = GRAPH_SIZE.width, pad = 0) { return pad + ply / Math.max(1, total) * (width - 2 * pad); }
export function winY(white: number, height = GRAPH_SIZE.height, pad = 0) { return pad + (100 - Math.min(100, Math.max(0, white))) / 100 * (height - 2 * pad); }

/** One point per reviewed ply; White's advantage is up. */
export function graphPoints(plies: ReviewPly[], total: number, width = GRAPH_SIZE.width, height = GRAPH_SIZE.height, pad = 0): GraphPoint[] {
  return [...plies].sort((a, b) => a.ply - b.ply).map(move => { const white = whiteAfter(move); return { ply: move.ply, x: plyX(move.ply, total, width, pad), y: winY(white, height, pad), white, move }; });
}

/** Snap a horizontal pixel position to the closest selectable ply (the start position, ply 0, is always selectable). */
export function nearestPly(x: number, plies: number[], total: number, width = GRAPH_SIZE.width, pad = 0): number {
  const raw = (x - pad) / Math.max(1, width - 2 * pad) * Math.max(1, total);
  let best = 0;
  for (const ply of plies) if (Math.abs(ply - raw) < Math.abs(best - raw)) best = ply;
  return best;
}

/** Keyboard stepping on the focused graph: always one ply, never a full move. */
export function keyTarget(key: string, current: number, last: number): number | null {
  if (key === "ArrowLeft") return Math.max(0, current - 1);
  if (key === "ArrowRight") return Math.min(Math.max(0, last), current + 1);
  if (key === "Home") return 0;
  if (key === "End") return Math.max(0, last);
  return null;
}

/** Calls `onSelect` only for a real change; returns whether it did. */
export function selectPly(ply: number | null, current: number, onSelect: (ply: number) => void) {
  if (ply === null || ply === current) return false;
  onSelect(ply); return true;
}

export function moveLabel(p: Pick<ReviewPly, "fenBefore" | "color" | "san">) {
  const number = p.fenBefore.split(" ")[5] ?? "?";
  return `${number}${p.color === "w" ? "." : "..."} ${p.san}`;
}

/** Compact White-relative eval such as +1.3, −0.4, M3, −M3 or # for a finished mate. */
export function evalText(analysis: Pick<AnalysisResult, "score" | "terminal">, fallbackWhite?: number) {
  if (analysis.terminal === "checkmate") return "#";
  if (analysis.terminal === "stalemate") return "½";
  const score = analysis.score;
  if (!score) return fallbackWhite === undefined ? "—" : `${Math.round(fallbackWhite)}%`;
  if (score.mate !== null) return score.mate === 0 ? "#" : `${score.mate < 0 ? "−" : ""}M${Math.abs(score.mate)}`;
  const pawns = (score.cp ?? 0) / 100;
  return pawns === 0 ? "0.0" : `${pawns > 0 ? "+" : "−"}${Math.abs(pawns).toFixed(1)}`;
}

export function tooltipParts(p: ReviewPly) {
  return { move: `${moveLabel(p)}${GLYPHS[p.classification]}`, classification: NAMES[p.classification], evaluation: evalText(p.afterAnalysis, whiteAfter(p)) };
}
export function tooltipText(p: ReviewPly) { const t = tooltipParts(p); return `${t.move} · ${t.classification} · ${t.evaluation}`; }

function useSize<T extends HTMLElement>() {
  const ref = useRef<T>(null), [size, setSize] = useState(GRAPH_SIZE);
  useEffect(() => {
    const node = ref.current; if (!node || typeof ResizeObserver === "undefined") return;
    const update = () => { const { width, height } = node.getBoundingClientRect(); if (width > 0 && height > 0) setSize(s => s.width === width && s.height === height ? s : { width, height }); };
    update(); const observer = new ResizeObserver(update); observer.observe(node);
    return () => observer.disconnect();
  }, []);
  return [ref, size] as const;
}

export function EvalGraph({ plies, total, selectedPly, onSelect }: { plies: ReviewPly[]; total: number; selectedPly: number; onSelect(ply: number): void }) {
  const [plotRef, { width, height }] = useSize<HTMLDivElement>();
  const clip = useId().replace(/[^a-zA-Z0-9_-]/g, "");
  const [hover, setHover] = useState<number | null>(null), [focused, setFocused] = useState(false);
  const dragging = useRef(false), requested = useRef(selectedPly);
  useEffect(() => { requested.current = selectedPly; }, [selectedPly]);
  const last = Math.max(total, plies.reduce((max, p) => Math.max(max, p.ply), 0)), scale = Math.max(1, last);
  const points = graphPoints(plies, scale, width, height, GRAPH_PAD), byPly = new Map(points.map(p => [p.ply, p]));
  const mid = winY(50, height, GRAPH_PAD), selectable = points.map(p => p.ply);
  const first = points[0], startY = first?.ply === 1 ? winY(whiteBefore(first.move), height, GRAPH_PAD) : mid;
  const outline = [`${plyX(0, scale, width, GRAPH_PAD)},${startY}`, ...points.map(p => `${p.x},${p.y}`)];
  const area = points.length ? `M${plyX(0, scale, width, GRAPH_PAD)},${mid} L${outline.join(" L")} L${points.at(-1)!.x},${mid} Z` : "";
  const shown = hover ?? (focused ? selectedPly : null), tip = shown === null ? undefined : byPly.get(shown);
  const selected = byPly.get(selectedPly), cursorX = plyX(selectedPly, scale, width, GRAPH_PAD);

  const plyAt = (event: PointerEvent<HTMLDivElement>) => nearestPly(event.clientX - event.currentTarget.getBoundingClientRect().left, selectable, scale, width, GRAPH_PAD);
  const choose = (ply: number) => { if (selectPly(ply, requested.current, onSelect)) requested.current = ply; };
  const onPointerDown = (event: PointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return;
    dragging.current = true; try { event.currentTarget.setPointerCapture(event.pointerId); } catch { /* synthetic pointers */ }
    const ply = plyAt(event); setHover(ply); choose(ply);
  };
  const onPointerMove = (event: PointerEvent<HTMLDivElement>) => { const ply = plyAt(event); setHover(ply); if (dragging.current) choose(ply); };
  const endDrag = () => { dragging.current = false; };
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const target = keyTarget(event.key, requested.current, last); if (target === null) return;
    // preventDefault stops the app-wide arrow shortcut from stepping a second time.
    event.preventDefault(); event.stopPropagation(); setHover(null); choose(target);
  };

  const parts = tip ? tooltipParts(tip.move) : null, tipX = tip ? Math.min(Math.max(tip.x, 80), Math.max(80, width - 80)) : 0, below = tip ? tip.y < 44 : false;
  return <section className="panel eval-graph-panel" aria-label="Evaluation graph">
    <h2>Evaluation for White</h2>
    <p className="muted eval-graph-hint">White above the line. Click or drag to jump; ←/→ step one ply.</p>
    <div ref={plotRef} className="eval-graph-plot" tabIndex={0} role="slider" aria-label="Evaluation by ply" aria-orientation="horizontal"
      aria-valuemin={0} aria-valuemax={last} aria-valuenow={selectedPly} aria-valuetext={selected ? tooltipText(selected.move) : selectedPly === 0 ? "Starting position" : `Ply ${selectedPly}`}
      onPointerDown={onPointerDown} onPointerMove={onPointerMove} onPointerUp={endDrag} onPointerCancel={endDrag} onPointerLeave={() => { if (!dragging.current) setHover(null); }}
      onKeyDown={onKeyDown} onFocus={() => setFocused(true)} onBlur={() => { setFocused(false); setHover(null); }}>
      <svg className="eval-graph-svg" width={width} height={height} viewBox={`0 0 ${width} ${height}`} aria-hidden="true" focusable="false">
        <defs>
          <clipPath id={`${clip}-white`}><rect x={0} y={0} width={width} height={mid} /></clipPath>
          <clipPath id={`${clip}-black`}><rect x={0} y={mid} width={width} height={height - mid} /></clipPath>
        </defs>
        {area && <><path d={area} className="eval-graph-area white" clipPath={`url(#${clip}-white)`} /><path d={area} className="eval-graph-area black" clipPath={`url(#${clip}-black)`} /></>}
        <line x1={0} x2={width} y1={mid} y2={mid} className="eval-graph-midline" />
        {points.length > 0 && <polyline points={outline.join(" ")} className="eval-graph-line" />}
        {hover !== null && hover !== selectedPly && <line x1={plyX(hover, scale, width, GRAPH_PAD)} x2={plyX(hover, scale, width, GRAPH_PAD)} y1={0} y2={height} className="eval-graph-hover-line" />}
        <line x1={cursorX} x2={cursorX} y1={0} y2={height} className="eval-graph-cursor" data-cursor-ply={selectedPly} />
        {points.map(p => {
          const marked = MARKED.has(p.move.classification), active = p.ply === selectedPly;
          return <g key={p.ply} className={`eval-graph-dot ${p.move.classification}${marked ? " marked" : ""}${active ? " selected" : ""}${p.ply === hover ? " hovered" : ""}`} data-ply={p.ply}>
            <circle className="eval-graph-hit" cx={p.x} cy={p.y} r={HIT_RADIUS} />
            <circle className="eval-graph-mark" cx={p.x} cy={p.y} r={active ? 5 : marked ? 3.5 : 1.75} />
          </g>;
        })}
      </svg>
      {tip && <div className={`eval-graph-tooltip${below ? " below" : ""}`} role="tooltip" style={{ left: tipX, top: below ? tip.y + 10 : tip.y - 10 }}>
        <strong>{parts!.move}</strong> <span className={`eval-graph-class ${tip.move.classification}`}>{parts!.classification}</span> <span className="eval-graph-eval">{parts!.evaluation}</span>
      </div>}
    </div>
  </section>;
}
