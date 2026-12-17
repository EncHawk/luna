import type { Color } from "../../../../shared/types";
import type { MoveAnchor } from "../moveHover";

export type PreviewRole = "played" | "refutation" | "better" | "threat" | "best";
/** What to preview: the position BEFORE the first move, and the UCI follow-up from there. */
export interface PreviewTarget {
  fenBefore: string;
  /** UCI moves, validated as a whole before anything is shown. */
  line: readonly string[];
  role?: PreviewRole;
  /** Small heading, e.g. "Line 2". */
  label?: string;
  /** Free-form engine annotation, e.g. "+0.30 · depth 24". */
  evalLabel?: string;
  /** Cap on animated plies (default 10). The whole line is still validated. */
  maxPlies?: number;
  /** Override the provider's board orientation for this target. */
  orientation?: Color;
}
export type PreviewAnchor = MoveAnchor | Element;
export interface ShowOptions {
  /** Stable identity of the trigger. Re-showing the same owner keeps the first target (pinned). */
  owner?: string;
  /** Skip the hover-intent delay (keyboard focus, long-press). */
  immediate?: boolean;
  /** Element whose bounds track scrolling and whose pointerdown does not count as "outside". */
  element?: Element;
}
export const DEFAULT_MAX_PLIES = 10;
export const INTENT_MS = 120;
export const GRACE_MS = 140;
export const LONG_PRESS_MS = 450;
