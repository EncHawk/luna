import { useEffect, useLayoutEffect, useRef, useState, type MutableRefObject } from "react";
import type { Square } from "../../../shared/types";
import { diffBoards, moveSound, type PieceMove } from "./animation";
import { playBoardSound, type SoundSet } from "./sounds";

/** Layout effect in the browser (runs before paint, so no frame shows the piece already moved); plain effect when server-rendered. */
const useBeforePaint = typeof document === "undefined" ? useEffect : useLayoutEffect;
export const prefersReducedMotion = () => !!globalThis.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

/**
 * Reacts to board changes before paint: plays the optional sound and returns the slides to animate.
 * `dropped` names the square a piece was just dragged to; that piece is already there, so it never slides.
 */
export function useBoardMotion(board: readonly string[], options: { animate: boolean; sound: SoundSet | null; lastMove?: { uci: string; san: string } | undefined }, dropped: MutableRefObject<Square | null>) {
  const previous = useRef<readonly string[] | null>(null);
  const [motion, setMotion] = useState<{ moves: PieceMove[]; token: number }>({ moves: [], token: 0 });
  const key = board.join("/");
  useBeforePaint(() => {
    const before = previous.current; previous.current = board;
    const target = dropped.current; dropped.current = null;
    if (!before || before.join("/") === key) return;
    if (options.sound) { const sound = moveSound(before, board, options.lastMove); if (sound) playBoardSound(sound, options.sound); }
    const moves = options.animate && !prefersReducedMotion() ? diffBoards(before, board).filter(move => move.to !== target) : [];
    setMotion(current => ({ moves, token: current.token + 1 }));
  }, [key]);
  return motion;
}
