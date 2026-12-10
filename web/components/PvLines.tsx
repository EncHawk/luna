import type { Line } from "../../shared/types";
import { evalLabel } from "./EvalBar";

/**
 * One truncated line per principal variation (eval, then the moves). Clicking a line plays its first
 * move when `onPlay` is given (Analyze); otherwise the click is handed to `onPreview` (e.g. toggling the
 * line's arrow on pages where the board is not playable).
 */
export function PvLines({ lines, loading, disabled, onHover, onPreview, onPlay, max = 3 }: {
  lines: Line[]; loading: boolean; disabled: boolean; max?: number;
  onHover: (line: Line | null) => void; onPreview?: (line: Line) => void; onPlay?: (uci: string) => void;
}) {
  if (loading && !lines.length) return <div aria-label="Loading engine lines" className="pv-skeleton">{[1, 2, 3].slice(0, max).map(n => <div key={n}>Analyzing line {n}…</div>)}</div>;
  return <ol className="pv-lines" aria-label="Engine lines">{lines.slice(0, max).map(line => {
    const moves = line.pvSan.slice(0, 8).join(" ");
    return <li key={line.rank} onMouseEnter={() => onHover(line)} onMouseLeave={() => onHover(null)}>
      <button className="pv-line" title={line.pvSan.join(" ")} onFocus={() => onHover(line)} onBlur={() => onHover(null)} disabled={disabled}
        onClick={() => onPlay ? onPlay(line.move.uci) : onPreview?.(line)}
        aria-label={onPlay ? `Play ${line.move.san} (line ${line.rank}, ${evalLabel(line.score)}: ${moves})` : `Line ${line.rank}, ${evalLabel(line.score)}: ${moves}`}>
        <span className="eval-badge" title="Evaluation for White">{evalLabel(line.score)}</span>
        <span className="pv-moves"><strong>{line.move.san}</strong> {line.pvSan.slice(1, 12).join(" ")}</span>
      </button>
    </li>;
  })}</ol>;
}
