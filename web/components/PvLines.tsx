import { Fragment } from "react";
import type { Line } from "../../shared/types";
import { evalLabel } from "./EvalBar";
import { fenAfter, usePreviewTriggers, type PreviewTarget } from "./board/preview";

/**
 * One truncated line per principal variation (eval, then the moves). Clicking a line plays its first
 * move when `onPlay` is given (Analyze); otherwise the click is handed to `onPreview` (e.g. toggling the
 * line's arrow on pages where the board is not playable).
 *
 * Mini-board preview (opt-in): pass `fen` (the position the lines were computed for) inside a
 * `MovePreviewProvider`. Hovering / focusing / long-pressing a row previews the whole line; hovering a
 * single move previews the follow-up FROM THAT MOVE onward (position before it + the rest of the PV).
 * The preview is pinned to the line it opened with until hover ends, so deepening engine output never
 * makes it jitter. It is strictly before-click: the click behaviour above is unchanged. With preview on,
 * `disabled` rows use `aria-disabled` (not the `disabled` attribute) so they can still be previewed.
 */
export function PvLines({ lines, loading, disabled, onHover, onPreview, onPlay, max = 3, fen, previewPlies }: {
  lines: Line[]; loading: boolean; disabled: boolean; max?: number;
  onHover: (line: Line | null) => void; onPreview?: (line: Line) => void; onPlay?: (uci: string) => void;
  fen?: string; previewPlies?: number;
}) {
  const triggers = usePreviewTriggers(), preview = !!(triggers && fen);
  if (loading && !lines.length) return <div aria-label="Loading engine lines" className="pv-skeleton">{[1, 2, 3].slice(0, max).map(n => <div key={n}>Analyzing line {n}…</div>)}</div>;
  const plyOf = (target: EventTarget | null) => {
    const token = target instanceof Element ? target.closest("[data-pv-ply]") : null;
    return token ? Number(token.getAttribute("data-pv-ply")) : 0;
  };
  const targetFor = (line: Line, ply: number): PreviewTarget | null => {
    const before = ply ? fenAfter(fen!, line.pvUci.slice(0, ply)) : fen!;
    if (!before) return null;
    return { fenBefore: before, line: line.pvUci.slice(ply), label: ply ? `Line ${line.rank} · from ${line.pvSan[ply]}` : `Line ${line.rank}`,
      evalLabel: `${evalLabel(line.score)} · d${line.depth}`, ...(previewPlies ? { maxPlies: previewPlies } : {}) };
  };
  const ownerOf = (line: Line, ply: number) => `${line.rank}:${ply}`;
  return <ol className="pv-lines" aria-label="Engine lines">{lines.slice(0, max).map(line => {
    const moves = line.pvSan.slice(0, 8).join(" ");
    const tokens = preview
      ? line.pvSan.slice(0, 12).map((san, ply) => <Fragment key={ply}>{ply ? " " : ""}{ply ? <span data-pv-ply={ply}>{san}</span> : <strong data-pv-ply={0}>{san}</strong>}</Fragment>)
      : <><strong>{line.move.san}</strong> {line.pvSan.slice(1, 12).join(" ")}</>;
    const hoverIn = (event: React.PointerEvent<HTMLButtonElement>) => {
      const ply = plyOf(event.target), target = targetFor(line, ply);
      if (target) triggers!.hoverIn(ownerOf(line, ply), target, event.currentTarget, event);
    };
    return <li key={line.rank} onMouseEnter={() => onHover(line)} onMouseLeave={() => onHover(null)}>
      <button className={preview ? "pv-line preview-trigger" : "pv-line"} title={line.pvSan.join(" ")} onFocus={event => { onHover(line); const target = preview && targetFor(line, 0); if (target) triggers!.focusIn(ownerOf(line, 0), target, event.currentTarget); }}
        onBlur={() => { onHover(null); if (preview) triggers!.focusOut(ownerOf(line, 0)); }}
        {...(preview ? { "aria-disabled": disabled } : { disabled })}
        {...(preview ? {
          onPointerOver: hoverIn,
          onPointerMove: (event: React.PointerEvent<HTMLButtonElement>) => { triggers!.hoverMove(ownerOf(line, plyOf(event.target)), event.currentTarget, event); triggers!.pressMove(event); },
          onPointerOut: (event: React.PointerEvent<HTMLButtonElement>) => triggers!.hoverOut(ownerOf(line, plyOf(event.target)), event),
          onPointerDown: (event: React.PointerEvent<HTMLButtonElement>) => { const ply = plyOf(event.target), target = targetFor(line, ply); if (target) triggers!.pressStart(ownerOf(line, ply), target, event.currentTarget, event); },
          onPointerUp: triggers!.pressEnd, onPointerCancel: triggers!.pressEnd,
          onContextMenu: (event: React.MouseEvent) => { if ((event.nativeEvent as Partial<PointerEvent>).pointerType === "touch") event.preventDefault(); },
        } : {})}
        onClick={() => {
          if (preview) { if (triggers!.swallowClick() || disabled) return; triggers!.hide(); }
          if (onPlay) onPlay(line.move.uci); else onPreview?.(line);
        }}
        aria-label={onPlay ? `Play ${line.move.san} (line ${line.rank}, ${evalLabel(line.score)}: ${moves})` : `Line ${line.rank}, ${evalLabel(line.score)}: ${moves}`}>
        <span className="eval-badge" title="Evaluation for White">{evalLabel(line.score)}</span>
        <span className="pv-moves">{tokens}</span>
      </button>
    </li>;
  })}</ol>;
}
