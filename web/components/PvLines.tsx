import type { Line } from "../../shared/types";
import { evalLabel } from "./EvalBar";

export function PvLines({ lines, loading, disabled, onHover, onPreview, onPlay }: {
  lines: Line[]; loading: boolean; disabled: boolean;
  onHover: (line: Line | null) => void; onPreview: (line: Line) => void; onPlay: (uci: string) => void;
}) {
  if (loading && !lines.length) return <div aria-label="Loading engine lines" className="pv-skeleton">{[1, 2, 3].map(n => <div key={n}>Analyzing line {n}…</div>)}</div>;
  return <ol tabIndex={0} className="pv-lines" aria-label="Engine lines">{lines.map(line => <li key={line.rank} onMouseEnter={() => onHover(line)} onMouseLeave={() => onHover(null)}>
    <span className="pv-rank">{line.rank}</span><span className="eval-badge" title="Evaluation for White">{evalLabel(line.score)}</span>
    <button className="pv-preview" onFocus={() => onHover(line)} onBlur={() => onHover(null)} onClick={() => onPreview(line)} disabled={disabled} aria-label={`Preview line ${line.rank}: ${line.pvSan.slice(0, 8).join(" ")}`}><strong>{line.move.san}</strong> {line.pvSan.slice(1, 8).join(" ")}<small>depth {line.depth}</small></button>
    <button className="small" disabled={disabled} onClick={() => onPlay(line.move.uci)} aria-label={`Play ${line.move.san}`}>Play</button>
  </li>)}</ol>;
}
