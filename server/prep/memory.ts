import type { AnalysisResult, Color } from "../../shared/types";
import type { PrepObservation } from "../../shared/prep";
import { forSide } from "../../shared/winprob";
import { Position } from "../chess/position";
import { classifyAnalysis } from "../facts/classify";

export function observation(input: { id: string; chapterId: string | null; fen: string; move: string; side: Color | null; bookKnown: boolean; bookMoves: string[]; repertoireMoves: Set<string>; preparedMoves: Set<string>; source: PrepObservation["source"]; sourceId: string; now?: number }, before?: AnalysisResult | null, after?: AnalysisResult | null): PrepObservation {
  const position = Position.fromStrictFen(input.fen), move = position.legalMoves().find(move => move.uci === input.move);
  if (!move) throw new Error("Observation requires a legal move");
  const verdict = before?.score && after?.score ? classifyAnalysis(before, after, move, position.turn) : null;
  const book = input.bookMoves.includes(move.uci), repertoire = input.repertoireMoves.has(move.uci), opponent = !!input.side && input.side !== position.turn;
  const flags: PrepObservation["flags"] = [];
  if (input.bookKnown && !book) flags.push("leftTheory");
  if (input.side === position.turn && !repertoire) flags.push("repertoireDeviation");
  if (opponent && !book && !input.preparedMoves.has(move.uci)) flags.push("unpreparedSurprise");
  if (!opponent && verdict && ["mistake", "blunder"].includes(verdict.classification)) flags.push("engineMistake");
  const best = before?.lines[0], accepted = before && best ? before.lines.filter(line => forSide(best.score, position.turn).winPct - forSide(line.score, position.turn).winPct <= 2).map(line => line.move.uci) : [];
  return { id: input.id, chapterId: input.chapterId, fen: position.fen(), move: move.uci, san: move.san, source: input.source, side: input.side, sourceId: input.sourceId, classification: verdict?.classification ?? null, loss: verdict?.loss ?? null, flags, book, repertoire, createdAt: input.now ?? Date.now(), ...(best ? { bestMove: best.move.uci, accepted, depth: before!.depth } : {}) };
}

export function assessObservation(item: PrepObservation, before: AnalysisResult, after: AnalysisResult): PrepObservation {
  const p = Position.fromStrictFen(item.fen), move = p.legalMoves().find(move => move.uci === item.move)!;
  const verdict = classifyAnalysis(before, after, move, p.turn), best = before.lines[0];
  const flags: PrepObservation["flags"] = item.flags.filter(flag => flag !== "engineMistake");
  if ((!item.side || item.side === p.turn) && ["mistake", "blunder"].includes(verdict.classification)) flags.push("engineMistake");
  return { ...item, classification: verdict.classification, loss: verdict.loss, flags, ...(best ? { bestMove: best.move.uci, accepted: before.lines.filter(line => forSide(best.score, p.turn).winPct - forSide(line.score, p.turn).winPct <= 2).map(line => line.move.uci), depth: before.depth } : {}) };
}
