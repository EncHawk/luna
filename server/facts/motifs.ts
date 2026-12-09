import type { AnalysisResult, Move, Probes, ReviewPly, ThemeTag } from "../../shared/types";
import { Position } from "../chess/position";
import { computeMoveFacts } from "./index";
import { kingSafetyFacts } from "./king-safety";
import { phase } from "./structure";
import { lineFacts, moveTactics } from "./tactics";

function startsTactic(position: Position, move: Move): boolean {
  if (move.flags.includes("mate")) return true;
  const facts = moveTactics(position);
  return facts.some(f => f.side === position.turn && (f.type === "fork" || f.type === "discovered") && f.data.move.uci === move.uci) ||
    lineFacts(position.play(move.uci)).some(f => f.side === position.turn && f.type === "skewer" && f.data.attacker === move.to);
}
export function mistakeTags(ply: Pick<ReviewPly, "fenBefore" | "move" | "bestMove" | "flags" | "loss">, afterAnalysis: AnalysisResult, probes?: Probes): ThemeTag[] {
  const position = Position.fromStrictFen(ply.fenBefore), after = position.play(ply.move.uci);
  const moveFacts = computeMoveFacts(position, ply.move, probes, afterAnalysis, ply.loss), tags: ThemeTag[] = [];
  if (ply.loss >= 10 && probes?.threatBefore.real && !moveFacts.parriesThreat) tags.push("ignored_threat");
  if (ply.loss >= 10 && moveFacts.leavesHanging.length) tags.push("hung_piece");
  if (startsTactic(position, ply.bestMove) && !startsTactic(position, ply.move)) tags.push("missed_tactic");
  if (ply.flags.includes("missed_mate")) tags.push("missed_mate");
  if (moveFacts.refutation && startsTactic(after, moveFacts.refutation.move)) tags.push("allowed_tactic");
  if (ply.loss >= 10 && kingSafetyFacts(after).some(f => f.type === "king_safety" && f.side === position.turn && f.data.attackers.length >= 3)) tags.push("king_exposed");
  if (!tags.length && ply.loss >= 10) tags.push(phase(position) === "endgame" ? "endgame_technique" : "positional");
  return tags;
}
