import { useEffect, useRef, useState } from "react";
import type { Score } from "../../shared/types";

export function settledEvalScore(previous: Score | null, incoming: Score | null, settled: boolean): Score | null {
  return settled ? incoming : previous;
}

export function evalBarValue(from: number, target: number, elapsed: number): number {
  return from + (target - from) * Math.min(1, Math.max(0, elapsed / 500));
}

export function useEvalBar(score: Score | null, settled: boolean) {
  const [previous, setPrevious] = useState(() => settledEvalScore(null, score, settled));
  const displayed = settledEvalScore(previous, score, settled);
  const [value, setValue] = useState(() => displayed?.winPct ?? 50);
  const current = useRef(value);

  useEffect(() => {
    // Analyze accepts only completed searches; resets, cancelled searches and depth updates hold.
    if (!settled) return;
    setPrevious(score);
    const target = score?.winPct ?? 50;
    const update = (next: number) => { current.current = next; setValue(next); };
    const motion = window.matchMedia("(prefers-reduced-motion: reduce)");
    // A withheld quiz score must disappear immediately, including its previous advantage.
    if (!score || motion.matches) { update(target); return; }
    const from = current.current, start = performance.now();
    let frame: number;
    const animate = (now: number) => {
      update(evalBarValue(from, target, now - start));
      if (now - start < 500) frame = requestAnimationFrame(animate);
    };
    const reduceMotion = () => {
      if (motion.matches) { cancelAnimationFrame(frame); update(target); }
    };
    if (from === target) return;
    frame = requestAnimationFrame(animate);
    motion.addEventListener("change", reduceMotion);
    return () => {
      cancelAnimationFrame(frame);
      motion.removeEventListener("change", reduceMotion);
    };
  }, [score, settled]);

  return { score: displayed, value: displayed ? value : 50 };
}
