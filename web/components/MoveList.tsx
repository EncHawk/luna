import { useCurrentMove } from "../hooks/currentMove";
import type { GamePly, ReviewPly } from "../../shared/types";
const glyph = { best: "", good: "", inaccuracy: "?!", mistake: "?", blunder: "??", only_move: "!" };
export function MoveList({ plies, reviewed, selectedPly, onSelect }: { plies: GamePly[]; reviewed: ReviewPly[]; selectedPly: number; onSelect(ply: number): void }) {
  const scroll = useCurrentMove(selectedPly);
  const results = new Map(reviewed.map(p => [p.ply, p]));
  return <section className="panel moves-panel"><div className="panel-heading"><h2>Moves</h2><button onClick={() => onSelect(0)} aria-current={selectedPly === 0 ? "step" : undefined}>Starting position</button></div>
    <ol ref={scroll} tabIndex={0} className="review-moves" aria-label="Game moves">{plies.map(p => { const result = results.get(p.ply); const fullmove = p.fenBefore.split(" ")[5], black = p.fenBefore.split(" ")[1] === "b";
      return <li key={p.ply}><button className={`classification ${result?.classification ?? "pending"}`} aria-current={selectedPly === p.ply ? "step" : undefined} title={result ? `${result.classification}: ${result.loss.toFixed(1)} points lost` : "Awaiting review"} onClick={() => onSelect(p.ply)}><span className="muted">{fullmove}{black ? "…" : "."}</span> {p.san}{result ? glyph[result.classification] : ""}<span className="sr-only"> {result?.classification ?? "pending"}</span></button></li>;
    })}</ol></section>;
}
