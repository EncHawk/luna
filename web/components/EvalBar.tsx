import type { Color, Score } from "../../shared/types";

export function evalLabel(score: Score | null): string {
  if (!score) return "—";
  if (score.mate !== null) return `${score.mate < 0 ? "−" : ""}M${Math.abs(score.mate)}`;
  const cp = score.cp ?? 0;
  return `${cp > 0 ? "+" : ""}${(cp / 100).toFixed(2)}`;
}
export function EvalBar({ score, orientation, loading }: { score: Score | null; orientation: Color; loading: boolean }) {
  const value = score?.winPct ?? 50;
  return <div className={`eval-bar ${orientation === "b" ? "flipped" : ""} ${loading && !score ? "pulsing" : ""}`}
    role="meter" aria-label="White expected score" aria-valuemin={0} aria-valuemax={100} aria-valuenow={value} aria-valuetext={`${value.toFixed(1)} percent, ${evalLabel(score)}`}>
    <div className="eval-white" style={{ height: `${value}%` }} /><span className="eval-label">{evalLabel(score)}</span>
  </div>;
}
