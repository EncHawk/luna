import type { EvidencePacket, HumanLike } from "../../shared/types";
import { curateFacts, FEATURES_VERSION, type InsightFeatures, type Side } from "../../server/insights/features";
import type { PuzzlePosition } from "./puzzles";

// The brief, its prompt and the features live in server/insights so the app and the dataset share them.
export * from "../../server/insights/features";

export function toFeatures(position: PuzzlePosition, packet: EvidencePacket, human: HumanLike | null, plies: number, rating = human?.rating as number): InsightFeatures {
  if (!Number.isFinite(rating)) throw new Error("A coaching rating is required when there is no human-move data");
  if (!packet.eval || !packet.lines.length) throw new Error(`No engine lines for puzzle ${position.puzzle.id}`);
  const [, turn, , , , fullmove] = position.fen.split(" ");
  const threat = packet.threats?.threatBefore;
  const facts = curateFacts(packet, human);
  return {
    version: FEATURES_VERSION, puzzleId: position.puzzle.id, phase: position.puzzle.phase, themes: position.puzzle.themes,
    solution: position.solution, puzzleRating: position.puzzle.rating,
    fen: position.fen, turn: turn as Side, fullmove: Number(fullmove), rating, depth: packet.meta.depth, engine: packet.meta.engine,
    lastMove: packet.lastMove ? { fenBefore: packet.lastMove.fenBefore, uci: packet.lastMove.move.uci, san: packet.lastMove.move.san } : null,
    eval: { cp: packet.eval.cp, mate: packet.eval.mate, winPct: packet.eval.winPct },
    lines: packet.lines.map(l => ({ san: l.move.san, uci: l.move.uci, pvSan: l.pvSan.slice(0, plies), pvUci: l.pvUci.slice(0, plies), cp: l.score.cp, mate: l.score.mate, winPct: l.score.winPct })),
    human: human ? { moves: human.moves.map(m => ({ uci: m.uci, san: m.san, prob: Math.round(m.prob * 10) / 10 })), flags: human.flags } : null,
    facts,
    threat: threat?.real && threat.threatMove && threat.fen && threat.pvSan?.length
      ? { fen: threat.fen, side: turn === "w" ? "b" : "w", san: threat.threatMove.san, pvSan: threat.pvSan.slice(0, plies), pvUci: (threat.pvUci ?? []).slice(0, plies), swingPct: Math.round((threat.swingPct ?? 0) * 10) / 10 }
      : null,
  };
}
