import { Position } from "../chess/position";
import { numbered, type Side } from "./features";

/** The moves a player's question walks through, from the position on the board. */
export interface QuestionLine { played: { san: string; uci: string; fenBefore: string }[]; fen: string; label: string; skipped: string[] }

// Uppercase pieces only: a lowercase "bc4" is ambiguous, and bare squares need move context.
const TOKEN = /(?<![\w-])(?:O-O-O|O-O|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?)[+#!?]*(?![\w-])/g;
const LOCATION = /\b(?:on|at|from|to|square|pawn|of)\s+$/i;
const strip = (san: string) => san.replace(/[+#!?]+$/, "");

/**
 * Luna was trained to explain one position, not to calculate. A question that names moves
 * ("after Bc4, isn't there Nxe4?") is answered by playing those moves and explaining the position
 * they reach. Moves are played in order while they stay legal; the rest are reported back.
 */
export function questionLine(fen: string, question: string): QuestionLine | null {
  const tokens = [...question.matchAll(TOKEN)].filter(m => m[0].length > 2 || !LOCATION.test(question.slice(0, m.index))).map(m => strip(m[0]));
  if (!tokens.length) return null;
  let position = Position.fromStrictFen(fen);
  const played: QuestionLine["played"] = [];
  let i = 0;
  for (; i < tokens.length; i++) {
    const move = position.legalMoves().find(m => strip(m.san) === tokens[i]);
    if (!move) break;
    played.push({ san: move.san, uci: move.uci, fenBefore: position.fen() });
    position = position.play(move.uci);
  }
  if (!played.length) return null;
  const [, turn, , , , fullmove] = fen.split(" ");
  return { played, fen: position.fen(), label: numbered(played.map(m => m.san), turn as Side, Number(fullmove)), skipped: tokens.slice(i) };
}
