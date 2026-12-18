
// Uppercase pieces only: a lowercase "bc4" is ambiguous, and bare squares need move context.
const TOKEN = /(?<![\w-])(?:O-O-O|O-O|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?)[+#!?]*(?![\w-])/g;
const LOCATION = /\b(?:on|at|from|to|square|pawn|of)\s+$/i;
const strip = (san: string) => san.replace(/[+#!?]+$/, "");

/** The SAN moves a question names, in order (squares after "on", "at" and the like are places, not moves). */
export function questionMoves(question: string): string[] {
  return [...question.matchAll(TOKEN)].filter(m => m[0].length > 2 || !LOCATION.test(question.slice(0, m.index))).map(m => strip(m[0]));
}
