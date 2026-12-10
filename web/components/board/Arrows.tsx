import { useId } from "react";
import type { Color, Square } from "../../../shared/types";
import { squareToCoordinates } from "./useBoardInput";
export interface Arrow { from: Square; to: Square; kind?: "best" | "alt" | "threat" | "human" | "claim" }
export function arrowCoordinates(arrow: Arrow, orientation: Color) {
  const from = squareToCoordinates(arrow.from, orientation), to = squareToCoordinates(arrow.to, orientation);
  return { x1: from.x + 50, y1: from.y + 50, x2: to.x + 50, y2: to.y + 50 };
}
export function Arrows({ arrows, orientation }: { arrows: Arrow[]; orientation: Color }) {
  const id = useId().replace(/:/g, "");
  return <g pointerEvents="none" aria-hidden="true"><defs>{["best", "alt", "threat", "human", "claim"].map(kind => <marker key={kind} id={`${id}-${kind}`} markerWidth="3" markerHeight="3" refX="2.4" refY="1.5" orient="auto"><path d="M0,0 L3,1.5 L0,3 Z" fill={`var(--arrow-${kind})`} /></marker>)}</defs>
    {arrows.map((arrow, i) => <line key={i} {...arrowCoordinates(arrow, orientation)} stroke={`var(--arrow-${arrow.kind ?? "best"})`} strokeWidth="16" opacity=".8" markerEnd={`url(#${id}-${arrow.kind ?? "best"})`} />)}
  </g>;
}
