import { useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import type { Color, Square } from "../../../shared/types";
import { Board } from "./Board";
import { hoverLine, hoverMotionPrefs, placeHoverBoard, playHoverLine, type MoveAnchor, type MoveRef } from "./moveHover";
import { prefersReducedMotion } from "./useBoardMotion";
import "./MoveHoverBoard.css";

export interface MoveHoverBoardProps extends Pick<MoveRef, "fenBefore" | "line">, Partial<Pick<MoveRef, "lineSan" | "role">> {
  orientation: Color;
  anchor: MoveAnchor;
}
const useBeforePaint = typeof document === "undefined" ? useEffect : useLayoutEffect;

export function MoveHoverBoard({ fenBefore, line, orientation, role, anchor }: MoveHoverBoardProps) {
  const key = JSON.stringify([fenBefore, line]);
  const result = useMemo(() => hoverLine(fenBefore, line), [key]);
  const [step, setStep] = useState({ key, ply: 0 });
  const [reduced, setReduced] = useState(prefersReducedMotion);
  const root = useRef<HTMLDivElement>(null), caption = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ width: 216, height: 286 });
  const [viewport, setViewport] = useState({ width: 0, height: 0 });
  useEffect(() => playHoverLine(result.frames.length, ply => setStep({ key, ply })), [result]);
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
  const frame = result.frames[step.key === key ? Math.min(step.ply, result.frames.length - 1) : 0]!;
  const position = placeHoverBoard(anchor, size, viewport);
  const tag = role ? { played: "Your move", refutation: "Refutation", better: "Better was", threat: "Threat" }[role] : undefined;
  return createPortal(<div ref={root} className="move-hover-board" role="tooltip" aria-label="Move preview" data-ply={step.ply}
    style={{ left: position?.left ?? 0, top: position?.top ?? 0, visibility: position ? "visible" : "hidden" }}>
    {tag && <div className="move-hover-tag">{tag}</div>}
    <Board key={key} board={frame.board} turn={frame.turn} orientation={orientation} legalMoves={[]} interactive={false} onMove={() => {}}
      prefs={hoverMotionPrefs(reduced)} {...(frame.lastMove ? { lastMove: frame.lastMove, arrows: [{ from: frame.lastMove.uci.slice(0, 2) as Square, to: frame.lastMove.uci.slice(2, 4) as Square, kind: "claim" as const }] } : {})} />
    <div ref={caption} className="move-hover-caption">{result.valid ? frame.caption : "Line unavailable"}</div>
  </div>, document.body);
}
