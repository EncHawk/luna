import { prompt } from "./prompts";

/**
 * Engine lines for Luna, in the usual chess pairing: "W B, W B, W B" when White moves first, or
 * "..B, W B, W B" when the line starts with Black's move. Whose move each SAN is comes only from the
 * side to move, never from the model, so Luna can read sides off the commas.
 */
export function pairedLine(sans: readonly string[], turn: "w" | "b"): string {
  const pairs: string[] = [];
  let i = 0;
  if (turn === "b" && sans.length) pairs.push(`..${sans[i++]}`);
  for (; i < sans.length; i += 2) pairs.push(sans.slice(i, i + 2).join(" "));
  return pairs.join(", ");
}

/** The rule that teaches the format, for any prompt that shows paired lines (prompts/paired-lines). */
export const PAIRED_LINE_RULE = prompt("paired-lines");
