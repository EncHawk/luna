/**
 * # Move preview (hover mini-board) — reusable feature
 *
 * A small popup board that plays a follow-up line from a position BEFORE the user clicks anything.
 * One popup per page; every trigger on the page shares it.
 *
 * ## Public API (import only from this file)
 * - `<MovePreviewProvider orientation="w"|"b">` — mount once per page; owns the single popup and the
 *   Escape / scroll / tap-outside handling. Nested providers reuse the outermost one.
 * - `useMovePreview()` → `{ show(target, anchor, opts?), hide(prefix?) }` — imperative control.
 * - `<PreviewMove fenBefore line role? label? evalLabel? maxPlies? as="button"|"span">` — drop-in wrapper:
 *   hover (120 ms intent), keyboard focus, touch long-press (450 ms) and Escape.
 * - `usePreviewTriggers()` — lower-level event wiring for lists that delegate events (used by `PvLines`).
 * - `previewModel(target)` / `fenAfter(fen, uciMoves)` — pure helpers (validated frames, FEN after a path).
 *
 * ## Target
 * `{ fenBefore: FEN, line: UCI[], role?: "played"|"refutation"|"better"|"threat"|"best", label?, evalLabel?, maxPlies? = 10 }`.
 * Lines are UCI (canonical); SAN is derived by `hoverLine()`. The WHOLE line is validated with chessops before
 * anything is shown; an invalid line shows only the start position and "Line unavailable".
 *
 * ## Behaviour
 * - Hover intent 120 ms (sweeping the mouse does not flicker); hide grace 140 ms (the pointer may travel into the popup).
 * - Pinned: while a trigger stays hovered/focused the popup keeps the target it opened with, even if the
 *   caller re-renders with a newer (deeper) engine line. The next hover picks up the newer line.
 * - Never covers the trigger, never shifts layout (fixed, portalled), stays inside the viewport.
 * - `prefers-reduced-motion`: no animation; shows the final frame with step buttons.
 * - Keyboard: focus (`:focus-visible`) shows it, Escape hides it. Touch: long-press opens, tap elsewhere closes,
 *   and the click that follows a long-press is swallowed.
 *
 * ## Example
 * ```tsx
 * <MovePreviewProvider orientation="w">
 *   <PreviewMove as="button" fenBefore={fen} line={["e2e4", "e7e5", "g1f3"]} label="Line 1" evalLabel="+0.3">Nf3!</PreviewMove>
 * </MovePreviewProvider>
 * ```
 */
export { MovePreviewProvider, useMovePreview, useOptionalMovePreview, type MovePreviewApi } from "./MovePreviewProvider";
export { PreviewMove, usePreviewTriggers, type PreviewMoveProps, type PreviewTriggers } from "./triggers";
export { previewModel, fenAfter, type PreviewModel } from "./model";
export { DEFAULT_MAX_PLIES, GRACE_MS, INTENT_MS, LONG_PRESS_MS, type PreviewAnchor, type PreviewRole, type PreviewTarget, type ShowOptions } from "./types";
