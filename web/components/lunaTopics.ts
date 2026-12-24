import type { Classification, Color } from "../../shared/types";

/** Something a page wants Luna to explain first: a button, the question it asks, and the position it is about. */
export interface LunaTopic {
  label: string;
  question: string;
  /** The position the question is about when it is not the one on the board (a played move is judged from before it). */
  at?: { fen: string; lastMove?: { fenBefore: string; uci: string } | undefined } | undefined;
}

const VERDICT: Record<Classification, string> = {
  best: "it was the best move", only_move: "it was the only good move", good: "it was marked a good move",
  inaccuracy: "it was marked an inaccuracy", mistake: "it was marked a mistake", blunder: "it was marked a blunder",
};

/**
 * Asks Luna about one played move. The question names only that move, because the server has the
 * engine analyse every move a question names, in order, before Luna answers.
 */
export function moveTopic({ san, by, verdict, at }: { san: string; by: Color; verdict?: Classification | null | undefined; at?: LunaTopic["at"] }): LunaTopic {
  // Always the colour, never "I": Luna mixes up the sides when it has to work out who "I" is.
  const who = by === "w" ? "White" : "Black";
  const ask = !verdict ? "Is it a good move, and was there something better?"
    : ["best", "only_move", "good"].includes(verdict) ? "Why does it work?" : `Why is it wrong, and what should ${who} have played instead?`;
  return { label: `Explain ${san}`, question: `${who} played ${san} here${verdict ? `, and ${VERDICT[verdict]}` : ""}. ${ask}`, ...(at ? { at } : {}) };
}

/** Asks Luna about the move people at the chosen rating play most. */
export function humanTopic(san: string, isBest: boolean): LunaTopic {
  return { label: `Why ${san}?`, question: `Most players choose ${san} here. ${isBest ? "Why is it the right move?" : "Why is it tempting, and what does it miss?"}` };
}
