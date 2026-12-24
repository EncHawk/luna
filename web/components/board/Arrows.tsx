import { useId } from "react";
import type { Color, Square } from "../../../shared/types";
import type { Brush } from "./shapes";
import { squareToCoordinates } from "./useBoardInput";

export type ArrowKind = "best" | "alt" | "threat" | "human" | "claim" | Brush;
/** An arrow between two squares; from === to draws a circle on that square. `faded` is for engine hints. */
export interface Arrow { from: Square; to: Square; kind?: ArrowKind; faded?: boolean }
const KINDS: ArrowKind[] = ["best", "alt", "threat", "human", "claim", "green", "red", "blue", "yellow"];

export function arrowCoordinates(arrow: Arrow, orientation: Color) {
  const from = squareToCoordinates(arrow.from, orientation), to = squareToCoordinates(arrow.to, orientation);
  return { x1: from.x + 50, y1: from.y + 50, x2: to.x + 50, y2: to.y + 50 };
}
export function Arrows({ arrows, orientation }: { arrows: Arrow[]; orientation: Color }) {
  const id = useId().replace(/:/g, "");
  return <g className="board-arrows" pointerEvents="none" aria-hidden="true"><defs>{KINDS.map(kind => <marker key={kind} id={`${id}-${kind}`} markerWidth="3" markerHeight="3" refX="2.4" refY="1.5" orient="auto"><path d="M0,0 L3,1.5 L0,3 Z" fill={`var(--arrow-${kind})`} /></marker>)}</defs>
    {arrows.map((arrow, i) => {
      const kind = arrow.kind ?? "best", key = `${arrow.from}${arrow.to}${kind}${i}`;
      if (arrow.from === arrow.to) {
        const { x1, y1 } = arrowCoordinates(arrow, orientation);
        return <circle key={key} data-shape={`${arrow.from}${kind}`} cx={x1} cy={y1} r="45" fill="none" stroke={`var(--arrow-${kind})`} strokeWidth="7" opacity=".85" />;
      }
      const { x1, y1, x2, y2 } = arrowCoordinates(arrow, orientation), dx = Math.abs(x2 - x1), dy = Math.abs(y2 - y1);
      // Knight moves turn the corner: the long leg first, then the short one.
      if (dx + dy === 300 && dx && dy) return <path key={key} data-shape={`${arrow.from}${arrow.to}${kind}`} d={`M${x1},${y1} L${dx > dy ? `${x2},${y1}` : `${x1},${y2}`} L${x2},${y2}`} fill="none" stroke={`var(--arrow-${kind})`}
        strokeWidth={arrow.faded ? 13 : 16} strokeLinecap="round" strokeLinejoin="round" opacity={arrow.faded ? .55 : .8} markerEnd={`url(#${id}-${kind})`} />;
      return <line key={key} data-shape={`${arrow.from}${arrow.to}${kind}`} {...arrowCoordinates(arrow, orientation)} stroke={`var(--arrow-${kind})`} strokeWidth={arrow.faded ? 13 : 16} strokeLinecap="round"
        opacity={arrow.faded ? .55 : .8} markerEnd={`url(#${id}-${kind})`} />;
    })}
  </g>;
}
