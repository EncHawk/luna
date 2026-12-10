import { create } from "zustand";
import type { Color } from "../../shared/types";

// Each board context decides its orientation once; moves never flip it. A manual flip is
// remembered per context (and across reloads) until the user flips back.
export type BoardContext = "analyze" | "review" | "quiz";
const KEY = "talking-stockfish:flipped";
function stored(): Record<BoardContext, boolean> {
  const fallback = { analyze: false, review: false, quiz: false };
  try { return { ...fallback, ...JSON.parse(globalThis.localStorage?.getItem(KEY) ?? "{}") }; } catch { return fallback; }
}
export const useFlipStore = create<{ flipped: Record<BoardContext, boolean>; flip(context: BoardContext): void }>((set, get) => ({
  flipped: stored(),
  flip(context) {
    const flipped = { ...get().flipped, [context]: !get().flipped[context] }; set({ flipped });
    try { globalThis.localStorage?.setItem(KEY, JSON.stringify(flipped)); } catch {}
  },
}));
const other = (color: Color): Color => color === "w" ? "b" : "w";
/** Analyze uses the saved preference, Review the player's colour, quizzes the side to move at the start of the round. */
export function baseOrientation(context: BoardContext, input: { preference?: Color; side?: Color | undefined; turn?: Color | undefined }): Color {
  if (context === "review") return input.side ?? "w";
  if (context === "quiz") return input.turn ?? "w";
  return input.preference ?? "w";
}
export function applyFlip(base: Color, flipped: boolean): Color { return flipped ? other(base) : base; }
export function useBoardOrientation(context: BoardContext, input: Parameters<typeof baseOrientation>[1]) {
  const flipped = useFlipStore(s => s.flipped[context]), flip = useFlipStore(s => s.flip);
  return { orientation: applyFlip(baseOrientation(context, input), flipped), flip: () => flip(context) };
}
