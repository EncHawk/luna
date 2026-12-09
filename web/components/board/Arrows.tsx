import { useId } from "react";
import type { Color, Square } from "../../../shared/types";
import { squareToCoordinates } from "./useBoardInput";

export interface Arrow { from: Square; to: Square }
export function arrowCoordinates(arrow: Arrow, orientation: Color) {
  const from = squareToCoordinates(arrow.from, orientation), to = squareToCoordinates(arrow.to, orientation);
  return { x1: from.x + 50, y1: from.y + 50, x2: to.x + 50, y2: to.y + 50 };
}
export function Arrows({ arrows, orientation }: { arrows: Arrow[]; orientation: Color }) {
  const id = useId().replace(/:/g, "");
  return <g pointerEvents="none" aria-hidden="true"><defs><marker id={id} markerWidth="3" markerHeight="3" refX="2.4" refY="1.5" orient="auto"><path d="M0,0 L3,1.5 L0,3 Z" fill="var(--accent)" /></marker></defs>
    {arrows.map((arrow, i) => <line key={i} {...arrowCoordinates(arrow, orientation)} stroke="var(--accent)" strokeWidth="16" opacity=".8" markerEnd={`url(#${id})`} />)}
  </g>;
}
