import type { Database } from "bun:sqlite";
import type { ReviewPly } from "../../shared/types";
import { gamesRepository } from "../../server/db/repos/games";
import { reviewsRepository } from "../../server/db/repos/reviews";
import { parsePgnText } from "../../server/chess/pgn";
import { Position } from "../../server/chess/position";

export function reviewFixture(db: Database) {
  const game = gamesRepository(db).save(parsePgnText("1. e4 e5 2. Nf3 Nc6 *")[0]!, "pgn", "deck-fixture");
  const storage = reviewsRepository(db), review = storage.create(game, { gameId: game.id, depth: 16, multipv: 3 });
  for (const entry of game.plies) {
    const position = Position.fromStrictFen(entry.fenBefore), legal = position.legalMoves(), move = legal.find(m => m.uci === entry.uci)!;
    const best = legal.find(m => m.uci !== move.uci)!, alternative = legal.find(m => m.uci !== move.uci && m.uci !== best.uci)!;
    const whiteWin = position.turn === "w" ? 75 : 25;
    const lines = [best, alternative, move].map((m, i) => ({ rank: i + 1, move: m, depth: 16, score: { cp: 0, mate: null, winPct: whiteWin + (position.turn === "w" ? -1 : 1) * [0, 2, 10][i]! }, pvUci: [m.uci], pvSan: [m.san] }));
    const analysis = { fen: entry.fenBefore, depth: 16, multipv: 3, engine: "fixture", terminal: null, winner: null, score: lines[0]!.score, lines, evidence: null };
    const ply: ReviewPly = { ...entry, color: position.turn, move, bestMove: best, winBefore: 75, winAfter: 60, loss: 15, classification: "blunder", accuracy: 50, flags: [], tags: ["positional"], analysis, afterAnalysis: { ...analysis, fen: entry.fenAfter, lines: [] } };
    storage.addPly(review.id, ply, { white: 50, black: 50 });
  }
  storage.update(review.id, "done", { white: 50, black: 50 });
  return storage.get(review.id);
}
