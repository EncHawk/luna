import type { Color, Score } from "../../shared/types";
import { useEvalBar } from "../hooks/evalBar";

export function evalLabel(score: Score | null): string {
  if (!score) return "—";
  if (score.mate !== null) return `${score.mate < 0 ? "−" : ""}M${Math.abs(score.mate)}`;
  const cp = score.cp ?? 0;
  return `${cp > 0 ? "+" : ""}${(cp / 100).toFixed(2)}`;
}
export function EvalBar({ score, orientation, loading, settled = !loading }: { score: Score | null; orientation: Color; loading: boolean; settled?: boolean }) {
  const displayed = useEvalBar(score, settled);
  return <div className={`eval-bar ${orientation === "b" ? "flipped" : ""}`}
    role="meter" aria-label="White expected score" aria-valuemin={0} aria-valuemax={100} aria-valuenow={displayed.value} aria-valuetext={`${displayed.value.toFixed(1)} percent, ${evalLabel(displayed.score)}`}>
    <div className="eval-white" style={{ height: `${displayed.value}%` }} /><span className="eval-label">{evalLabel(displayed.score)}</span>
  </div>;
}
