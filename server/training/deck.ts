import { AppError } from "../../shared/errors";
import type { CardGrade, CardGradeResult, CardSchedule, Color, DeckCardSource, Review } from "../../shared/types";
import { forSide } from "../../shared/winprob";
import { Position } from "../chess/position";
import { mistakeTags } from "../facts/motifs";
import { phase } from "../facts/structure";
import { answerQuality, scheduleCard } from "./sm2";

export function cardsFromReview(review: Review, side: Color | undefined = review.side): DeckCardSource[] {
  if (review.status !== "done") throw new AppError("bad_request", "Finish the review before making cards");
  return review.plies.filter(p => (!side || p.color === side) && ["mistake", "blunder"].includes(p.classification)).map(ply => {
    const position = Position.fromStrictFen(ply.fenBefore), best = ply.analysis.lines[0]!;
    const bestWin = forSide(best.score, position.turn).winPct;
    const accepted = ply.analysis.lines.filter(line => bestWin - forSide(line.score, position.turn).winPct <= 2).map(line => line.move.uci);
    // Identity ignores clocks; keep a playable six-field canonical FEN in storage.
    const fen = position.fen().split(" ").slice(0, 4).join(" ") + " 0 1";
    return { fen, bestUci: best.move.uci, accepted, playedUci: ply.uci,
      tags: mistakeTags(ply, ply.afterAnalysis, ply.analysis.evidence?.threats), phase: phase(position), gameId: review.gameId, ply: ply.ply };
  });
}
export function gradeCard(card: DeckCardSource, previous: CardSchedule, input: CardGrade, now: number): CardGradeResult {
  const position = Position.fromStrictFen(card.fen), legal = position.legalMoves();
  if (!legal.some(move => move.uci === input.move)) throw new AppError("illegal_move", "Choose a legal move for this card");
  const correct = card.accepted.includes(input.move), move = (uci: string) => legal.find(m => m.uci === uci)!;
  return { correct, answer: { bestMove: move(card.bestUci), accepted: card.accepted.map(move), playedMove: move(card.playedUci) }, schedule: scheduleCard(previous, answerQuality(correct, input), now) };
}
