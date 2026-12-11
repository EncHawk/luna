import { evidencePacketSchema } from "../../shared/schemas";
import type { AnalysisResult, Color, EvidencePacket, Fact, HumanLike, Move, MoveFacts, Probes } from "../../shared/types";
import { forSide } from "../../shared/winprob";
import { captureGains } from "../chess/see";
import { materialAlongPv } from "../chess/material";
import { Position } from "../chess/position";
import { classifyMove } from "./classify";
import { fact, renderPieceList, sideName } from "./common";
import { hangingFacts, trappedFacts } from "./hanging";
import { kingSafetyFacts } from "./king-safety";
import { phase, structureFacts } from "./structure";
import { discoveredByMove, lineFacts, moveTactics } from "./tactics";
import { threatFacts } from "./threats";
export { renderPieceList } from "./common";

export function computeFacts(position: Position, analysis?: AnalysisResult, probes?: Probes): Fact[] {
  const material = position.material(), result = [...hangingFacts(position), ...lineFacts(position), ...moveTactics(position), ...trappedFacts(position), ...kingSafetyFacts(position), ...structureFacts(position), ...threatFacts(probes)];
  for (const side of ["w", "b"] as const) {
    const other = side === "w" ? "b" : "w", balance = material.balance * (side === "w" ? 1 : -1) || 0, counts = material.counts[side], theirs = material.counts[other];
    const imbalance: string[] = [];
    if (counts.b >= 2 && theirs.b < 2) imbalance.push("bishop pair");
    if (counts.r > theirs.r && counts.r - theirs.r === theirs.b + theirs.n - counts.b - counts.n) imbalance.push("exchange up");
    if (counts.p > theirs.p) imbalance.push(`${counts.p - theirs.p} extra pawn(s)`);
    result.push(fact({ type: "material", side, squares: [], pieces: [], salience: 30, data: { balance, imbalance }, text: `${sideName(side)} material balance is ${balance} pawns${imbalance.length ? ` (${imbalance.join(", ")})` : ""}.` }));
  }
  const [best, second] = analysis?.lines ?? [];
  if (best && second) {
    const gap = forSide(best.score, position.turn).winPct - forSide(second.score, position.turn).winPct;
    if (gap >= 15) result.push(fact({ type: "only_move", side: position.turn, squares: [best.move.from, best.move.to], pieces: [], salience: 65,
      data: { best: best.move, secondBest: second.move, gap }, text: `${best.move.san} beats ${second.move.san} by ${gap} win-percentage points.` }));
  }
  return result;
}
export function rankFacts(facts: Fact[], limit = 12): Fact[] {
  const unique = new Map(facts.map(f => [JSON.stringify([f.type, f.side, f.data]), f]));
  return [...unique.values()].sort((a, b) => b.salience - a.salience || a.type.localeCompare(b.type) || a.side.localeCompare(b.side) || JSON.stringify(a.data).localeCompare(JSON.stringify(b.data))).slice(0, limit);
}
export function computeMoveFacts(position: Position, move: Move, probes?: Probes, afterAnalysis?: AnalysisResult, loss = 0): MoveFacts {
  const after = position.play(move.uci), beforeHanging = hangingFacts(position).filter(f => f.side === position.turn), afterHanging = hangingFacts(after).filter(f => f.side === position.turn);
  const hangingSquares = (facts: Fact[]) => facts.map(f => f.squares[0]!);
  const before = hangingSquares(beforeHanging), next = hangingSquares(afterHanging);
  const threat = probes?.threatBefore, reply = afterAnalysis?.lines[0];
  const threatReply = threat?.threatMove ? after.legalMoves().find(m => m.uci === threat.threatMove!.uci) : undefined;
  const parriesThreat = !!threat?.real && !!threat.threatMove && (!threatReply || (threat.threatMove.flags.includes("capture") || threat.threatMove.flags.includes("mate")) && !threatReply.flags.includes("mate") && (!threatReply.flags.includes("capture") || after.see(threatReply) <= 0));
  return { flags: move.flags, ...(move.captured ? { captured: move.captured } : {}), seeAtDestination: -Math.max(0, ...captureGains(after.pieces(), move.to).map(g => g.gain)) || 0,
    leavesHanging: next.filter(sq => !before.includes(sq === move.to ? move.from : sq)),
    defends: position.pieces().filter(p => p.color === position.turn && position.attackers(p.square, after.turn).length)
      .map(p => p.square === move.from ? move.to : p.square).filter(sq => after.pieces().some(p => p.square === sq && p.color === position.turn) && !captureGains(after.pieces(), sq).some(g => g.gain > 0)),
    discoversAttack: discoveredByMove(position, move), parriesThreat, createsThreat: probes?.threatAfter.real ? probes.threatAfter : null,
    refutation: loss >= 5 && reply ? { move: reply.move, pvSan: reply.pvSan.slice(0, 12), pvUci: reply.pvUci.slice(0, 12) } : null,
    materialAlongPv: reply ? materialAlongPv(after, reply.pvUci.slice(0, 12)) : [],
  };
}
const noProbes = (): Probes => ({ threatBefore: { kind: "before", skipped: "not_requested", real: false }, threatAfter: { kind: "after", skipped: "no_move", real: false } });

export function buildEvidencePacket(position: Position, analysis: AnalysisResult, playedMove?: string, probes?: Probes, humanlike?: HumanLike, afterAnalysis?: AnalysisResult): EvidencePacket {
  if (analysis.fen !== position.fen()) throw new Error("Analysis does not match evidence position");
  const raw = computeFacts(position, analysis, probes), facts: Record<Color, Fact[]> = { w: rankFacts(raw.filter(f => f.side === "w")), b: rankFacts(raw.filter(f => f.side === "b")) };
  let id = 0; for (const side of ["w", "b"] as const) facts[side] = facts[side].map(f => ({ ...f, id: `f${++id}` }));
  const packet: EvidencePacket = {
    position: { fen: position.fen(), turn: position.turn, moveNumber: Number(position.fen().split(" ")[5]), phase: phase(position), pieces: renderPieceList(position) },
    eval: analysis.score, lines: analysis.lines.slice(0, 5).map(line => ({ rank: line.rank, move: line.move, score: line.score, pvSan: line.pvSan.slice(0, 12), pvUci: line.pvUci.slice(0, 12), materialAlongPv: materialAlongPv(position, line.pvUci.slice(0, 12)) })),
    facts, threats: probes ?? noProbes(), ...(humanlike ? { humanlike } : {}),
    meta: { evidenceVersion: "evidence.v1", engine: analysis.engine, depth: analysis.depth, multipv: analysis.multipv, generatedAt: null },
  };
  if (playedMove) {
    const move = position.legalMoves().find(m => m.uci === playedMove);
    const after = position.play(playedMove);
    if (!afterAnalysis || afterAnalysis.fen !== after.fen() || !analysis.score || !afterAnalysis.score) throw new Error("Played evidence requires matching after analysis and scores");
    const winBefore = forSide(analysis.score, position.turn).winPct, winAfter = forSide(afterAnalysis.score, position.turn).winPct, loss = Math.max(0, winBefore - winAfter);
    const rank = analysis.lines.find(l => l.move.uci === playedMove)?.rank ?? `outside top ${analysis.lines.length}`;
    const moveFacts = computeMoveFacts(position, move!, probes, afterAnalysis, loss);
    moveFacts.discoversAttack = moveFacts.discoversAttack.map(f => ({ ...f, id: `f${++id}` }));
    packet.playedMove = { move: move!, rank, winBefore, winAfter, loss, classification: classifyMove(loss, rank === 1, raw.some(f => f.type === "only_move")), refutationPv: moveFacts.refutation?.pvSan ?? [], facts: moveFacts };
  }
  return evidencePacketSchema.parse(packet);
}
