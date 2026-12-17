import type { CardGrade, CardSchedule } from "../../shared/types";

export function answerQuality(correct: boolean, { ms, hintsUsed }: Pick<CardGrade, "ms" | "hintsUsed">): number {
  return !correct ? 1 : hintsUsed > 0 ? 3 : ms < 5000 ? 5 : 4;
}
export function scheduleCard(previous: CardSchedule, quality: number, now: number): CardSchedule {
  if (!Number.isInteger(quality) || quality < 0 || quality > 5) throw new Error("Quality must be an integer from 0 to 5");
  const delta = 5 - quality, ease = Math.max(1.3, previous.ease + 0.1 - delta * (0.08 + delta * 0.02));
  const reps = quality < 3 ? 0 : previous.reps + 1;
  const intervalDays = reps <= 1 ? 1 : reps === 2 ? 6 : Math.max(1, Math.round(previous.intervalDays * ease));
  return { dueAt: now + intervalDays * 86400000, intervalDays, ease, reps, lapses: previous.lapses + Number(quality < 3), lastQuality: quality };
}
