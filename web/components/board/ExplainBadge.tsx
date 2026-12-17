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
 * Opens the explanation tab (BoardFrame keeps one tab open at a time) and starts an
 * explanation. If one is already running its button reads "Stop explanation", and we
 * leave it alone rather than cancelling it.
 */
export function explainFromBadge(openTab: (id: string) => void, root: Pick<Document, "querySelector"> | undefined = typeof document === "undefined" ? undefined : document) {
  openTab("explain");
  const button = root?.querySelector<HTMLButtonElement>("#under-explain [data-explain-action]");
  if (button && !button.disabled && button.getAttribute("aria-label") !== "Stop explanation") button.click();
}

export function ExplainBadge({ spot, orientation, onExplain }: { spot: BadgeSpot; orientation: Color; onExplain(): void }) {
  const { left, top, inside } = explainBadgePosition(spot.square, orientation), label = `Explain ${spot.san}`;
  return <div className="explain-badge-layer" data-square={spot.square}><div className={`explain-badge-anchor${inside ? " inside" : ""}`} style={{ left: `${left}%`, top: `${top}%` }}>
    <button className="explain-badge" type="button" aria-label={label} title={label} onClick={onExplain}>
      <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M6 5h12a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-6l-5 3v-3H6a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z" stroke="currentColor" strokeWidth="1.7" strokeLinejoin="round" /><path d="m12 7 .9 2.6L15.5 10l-2.6.9L12 13.5l-.9-2.6L8.5 10l2.6-.4L12 7Z" fill="currentColor" /></svg>
    </button>
  </div></div>;
}
