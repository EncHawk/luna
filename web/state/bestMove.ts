import { streams } from "../api/stream";
import { recallAnalysis, rememberAnalysis } from "./analysisMemory";
import { getEnginePrefs } from "./enginePrefs";
import { BEST_MOVE_DEPTH } from "./store";

/** Stockfish's move for the side to move, as soon as the search is past a shallow guess. Null when the game is over. */
export async function findBestMove(fen: string, signal: AbortSignal): Promise<string | null> {
  const known = recallAnalysis(fen), { depth, multipv } = getEnginePrefs();
  if (known && known.depth >= BEST_MOVE_DEPTH) return known.lines[0]!.move.uci;
  for await (const update of streams.analysis(fen, signal, { depth, multipv })) {
    const final = "fen" in update, best = update.lines[0];
    rememberAnalysis(fen, { lines: update.lines, depth: update.depth, score: final ? update.score : best?.score ?? null, multipv });
    if (final || best && update.depth >= BEST_MOVE_DEPTH) return best?.move.uci ?? null; // returning early stops the search
  }
  return null;
}
