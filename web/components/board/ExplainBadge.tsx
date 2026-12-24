import { Icon } from "../Icon";
import type { Color, Square } from "../../../shared/types";
import { squareToCoordinates } from "./useBoardInput";
import "./ExplainBadge.css";

/** Where the badge sits: the square to anchor on and the move it explains. */
export interface BadgeSpot { square: Square; san: string }

/**
 * Percent offsets inside the board for a badge anchored on `square`: horizontally centred,
 * floating above the square's top edge. On the top displayed rank there is no room above,
 * so it drops inside the square instead and stays on the board.
 */
export function explainBadgePosition(square: Square, orientation: Color): { left: number; top: number; inside: boolean } {
  const { x, y } = squareToCoordinates(square, orientation);
  return { left: (x + 50) / 8, top: y / 8, inside: y === 0 };
}

/** Analyze and Review: on the last move's destination, hidden while previewing or loading. */
export function lastMoveBadge(lastMove: { uci: string; san: string } | null | undefined, hidden: boolean): BadgeSpot | null {
  if (hidden || !lastMove) return null;
  return { square: lastMove.uci.slice(2, 4) as Square, san: lastMove.san };
}

/** Socratic and Train: only after the reveal, on the best move's origin square. */
export function revealBadge(bestMove: { from: Square; san: string } | null | undefined, revealed: boolean): BadgeSpot | null {
  if (!revealed || !bestMove) return null;
  return { square: bestMove.from, san: bestMove.san };
}

/**
 * Opens the Luna tab (BoardFrame keeps one tab open at a time) and asks Luna to explain. While it
 * answers, or once it has, there is no explain button, so an answer is never interrupted or repeated.
 */
export function explainFromBadge(openTab: (id: string) => void, root: Pick<Document, "querySelector"> | undefined = typeof document === "undefined" ? undefined : document) {
  openTab("explain");
  const button = root?.querySelector<HTMLButtonElement>("#under-explain [data-explain-action]");
  if (button && !button.disabled) button.click();
}

export function ExplainBadge({ spot, orientation, onExplain }: { spot: BadgeSpot; orientation: Color; onExplain(): void }) {
  const { left, top, inside } = explainBadgePosition(spot.square, orientation), label = `Explain ${spot.san}`;
  return <div className="explain-badge-layer" data-square={spot.square}><div className={`explain-badge-anchor${inside ? " inside" : ""}`} style={{ left: `${left}%`, top: `${top}%` }}>
    <button className="explain-badge" type="button" aria-label={label} title={label} onClick={onExplain}>
      <Icon name="luna" />
    </button>
  </div></div>;
}
