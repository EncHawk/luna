import type { GamePly, ReviewPly } from "../../shared/types";
import { MoveTable, type MoveCell } from "./frame/BoardFrame";
const glyph = { best: "", good: "", inaccuracy: "?!", mistake: "?", blunder: "??", only_move: "!" };
const commented = new Set(["inaccuracy", "mistake", "blunder"]);
/** Reviewed game moves as a two-column table with classification glyphs and inline comments. */
export function MoveList({ plies, reviewed, selectedPly, onSelect }: { plies: GamePly[]; reviewed: ReviewPly[]; selectedPly: number; onSelect(ply: number): void }) {
  const results = new Map(reviewed.map(p => [p.ply, p]));
  const moves: MoveCell[] = plies.map(p => {
    const result = results.get(p.ply), [, turn, , , , full] = p.fenBefore.split(" ");
    const label = result?.classification.replace("_", " ");
    return { ply: p.ply, san: p.san, color: turn === "b" ? "b" : "w", fullmove: Number(full) || 1, glyph: result ? glyph[result.classification] : "", tone: result?.classification ?? "pending",
      title: result ? `${result.classification}: ${result.loss.toFixed(1)} points lost` : "Awaiting review", srText: result?.classification ?? "pending",
      ...(result && (commented.has(result.classification) || result.flags.length) ? { comment: `${label![0]!.toUpperCase()}${label!.slice(1)} (−${result.loss.toFixed(1)}). Best was ${result.bestMove.san}.${result.flags.length ? " Missed a forced mate." : ""}` } : {}) };
  });
  return <MoveTable label="Game moves" moves={moves} selectedPly={selectedPly} onSelect={onSelect} startLabel="Starting position" />;
}
