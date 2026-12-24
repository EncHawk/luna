import { Icon } from "../Icon";
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import type { Color, Square } from "../../../shared/types";
import { Board } from "./Board";
import { hoverMotionPrefs, placeHoverBoard, playHoverLine, type MoveAnchor } from "./moveHover";
import { previewModel } from "./preview/model";
import type { PreviewTarget } from "./preview/types";
import { prefersReducedMotion } from "./useBoardMotion";
import "./MoveHoverBoard.css";

/** The popup surface. Pages should not render this directly: use `MovePreviewProvider` (board/preview). */
export interface MoveHoverBoardProps extends Pick<PreviewTarget, "fenBefore" | "line" | "role" | "label" | "evalLabel" | "maxPlies"> {
  orientation: Color;
  anchor: MoveAnchor;
  /** Lets the pointer travel into the popup (hide grace) and use the reduced-motion step buttons. */
  onPopupEnter?: () => void;
  onPopupLeave?: () => void;
}
const useBeforePaint = typeof document === "undefined" ? useEffect : useLayoutEffect;
const TAGS = { played: "Your move", refutation: "Refutation", better: "Better was", threat: "Threat", best: "Engine line" } as const;

export function MoveHoverBoard({ fenBefore, line, maxPlies, orientation, role, label, evalLabel, anchor, onPopupEnter, onPopupLeave }: MoveHoverBoardProps) {
  const key = JSON.stringify([fenBefore, line, maxPlies]);
  const result = useMemo(() => previewModel({ fenBefore, line, ...(maxPlies !== undefined ? { maxPlies } : {}) }), [key]);
  const last = result.frames.length - 1;
  const [reduced, setReduced] = useState(prefersReducedMotion);
  const [step, setStep] = useState({ key, ply: reduced ? last : 0 });
  const root = useRef<HTMLDivElement>(null), caption = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ width: 216, height: 286 });
  const [viewport, setViewport] = useState({ width: 0, height: 0 });
  // Reduced motion: no autoplay. Show the final frame and let the step buttons move through the line.
  useEffect(() => reduced ? (setStep({ key, ply: last }), () => {}) : playHoverLine(result.frames.length, ply => setStep({ key, ply })), [result, reduced]);
  useEffect(() => {
    const media = window.matchMedia("(prefers-reduced-motion: reduce)");
    const update = () => setReduced(media.matches);
    update(); media.addEventListener("change", update);
    return () => media.removeEventListener("change", update);
  }, []);
  useBeforePaint(() => {
    const measure = () => {
      setViewport({ width: window.innerWidth, height: window.innerHeight });
      if (root.current) { const rect = root.current.getBoundingClientRect(); setSize({ width: rect.width, height: rect.height }); }
    };
    measure(); window.addEventListener("resize", measure);
    const observer = new ResizeObserver(measure);
    if (root.current) observer.observe(root.current);
    return () => { window.removeEventListener("resize", measure); observer.disconnect(); };
  }, []);
  useBeforePaint(() => { if (caption.current) caption.current.scrollTop = caption.current.scrollHeight; }, [step]);
  if (typeof document === "undefined") return null;
  const ply = step.key === key ? Math.min(step.ply, last) : 0;
  const frame = result.frames[ply]!;
  const position = placeHoverBoard(anchor, size, viewport);
  const tag = role ? TAGS[role] : undefined;
  const move = (delta: number) => setStep({ key, ply: Math.max(0, Math.min(last, ply + delta)) });
  return createPortal(<div ref={root} className="move-hover-board" role="tooltip" aria-label="Move preview" data-ply={ply} data-role={role}
    onPointerEnter={onPopupEnter} onPointerLeave={onPopupLeave}
    style={{ left: position?.left ?? 0, top: position?.top ?? 0, visibility: position ? "visible" : "hidden" }}>
    {(tag || label || evalLabel) && <div className="move-hover-head">{tag && <span className="move-hover-tag">{tag}</span>}{label && <span className="move-hover-label">{label}</span>}{evalLabel && <span className="move-hover-eval">{evalLabel}</span>}</div>}
    <Board key={key} board={frame.board} turn={frame.turn} orientation={orientation} legalMoves={[]} interactive={false} onMove={() => {}}
      prefs={hoverMotionPrefs(reduced)} {...(frame.lastMove ? { lastMove: frame.lastMove, arrows: [{ from: frame.lastMove.uci.slice(0, 2) as Square, to: frame.lastMove.uci.slice(2, 4) as Square, kind: "claim" as const }] } : {})} />
    <div ref={caption} className="move-hover-caption">{result.valid ? frame.caption : "Line unavailable"}</div>
    {reduced && last > 0 && <div className="move-hover-steps" role="group" aria-label="Step through the previewed line">
      <button type="button" aria-label="Previous move" disabled={ply === 0} onClick={() => move(-1)}><Icon name="prev" /></button>
      <span aria-live="polite">{ply}/{last}</span>
      <button type="button" aria-label="Next move" disabled={ply === last} onClick={() => move(1)}><Icon name="next" /></button>
    </div>}
  </div>, document.body);
}
