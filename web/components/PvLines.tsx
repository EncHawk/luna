import type { Line } from "../../shared/types";
import { evalLabel } from "./EvalBar";

/** One truncated line per principal variation; the line previews it, ▶ plays its first move. */
export function PvLines({ lines, loading, disabled, onHover, onPreview, onPlay, max = 3 }: {
  lines: Line[]; loading: boolean; disabled: boolean; max?: number;
  onHover: (line: Line | null) => void; onPreview: (line: Line) => void; onPlay?: (uci: string) => void;
}) {
  if (loading && !lines.length) return <div aria-label="Loading engine lines" className="pv-skeleton">{[1, 2, 3].slice(0, max).map(n => <div key={n}>Analyzing line {n}…</div>)}</div>;
  return <ol className="pv-lines" aria-label="Engine lines">{lines.slice(0, max).map(line => <li key={line.rank} onMouseEnter={() => onHover(line)} onMouseLeave={() => onHover(null)}>
    <span className="eval-badge" title="Evaluation for White">{evalLabel(line.score)}</span>
    <button className="pv-preview" title={line.pvSan.join(" ")} onFocus={() => onHover(line)} onBlur={() => onHover(null)} onClick={() => onPreview(line)} disabled={disabled} aria-label={`Preview line ${line.rank}: ${line.pvSan.slice(0, 8).join(" ")}`}><strong>{line.move.san}</strong> {line.pvSan.slice(1, 12).join(" ")}</button>
    {onPlay && <button className="pv-play" disabled={disabled} onClick={() => onPlay(line.move.uci)} aria-label={`Play ${line.move.san}`}>▶</button>}
  </li>)}</ol>;
}
