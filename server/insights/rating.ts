/**
 * Luna learned to tag claims with the player's rating ("hard to find at this rating", "the move
 * almost everyone at this level plays"): over half of its training answers do. The player should not
 * see that, and a prompt cannot unteach it, so the phrases are removed from every answer in code.
 */
const LEVEL = String.raw`(?:this|that|your|the given|their|the player's|a (?:club|similar)) (?:rating|level)`;
const RULES: [RegExp, string][] = [
  // "At this rating, Nf3 is …" → "Nf3 is …"
  [new RegExp(String.raw`(^|[.!?]\s+)(?:at|for|around|near) ${LEVEL},?\s*`, "gi"), "$1\u0000"],
  // "… hard to find at this rating." / "… for players at this level" / "… of this rating"
  [new RegExp(String.raw`,?\s+(?:at|for|around|near|of|from) ${LEVEL}\b`, "gi"), ""],
  // "players rated about 1500" → "players"; "a 1500-rated player" → "a player"; "at 1500" → ""
  [/\s+rated (?:about |around |near )?\d{4}\b/gi, ""],
  [/\b(a|an|the) \d{4}(?:-rated)? (players?|opponents?)\b/gi, "$1 $2"],
  [/\b(?:at|around|near) (?:the )?\d{4}(?: level| rating)?\b,?\s*/gi, ""],
  // Whatever remains: "this rating" / "this level" as a bare phrase.
  [new RegExp(String.raw`,?\s*\b${LEVEL}\b`, "gi"), ""],
];

export function dropRatingTalk(text: string): string {
  let out = text;
  for (const [re, to] of RULES) out = out.replace(re, to);
  return out
    // Capitalise a sentence whose opening phrase was removed, unless it now starts with a move ("dxc3", "e5").
    .replace(/\u0000(\S+)/g, (_, word: string) => /^[a-h](?:x|[1-8])/.test(word) ? word : word[0]!.toUpperCase() + word.slice(1))
    .replace(/[ \t]{2,}/g, " ").replace(/\s+([,.;:!?])/g, "$1").replace(/,([.!?])/g, "$1").trim();
}
