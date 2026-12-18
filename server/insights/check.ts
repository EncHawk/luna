import { Position } from "../chess/position";
import type { InsightFeatures, InsightScore } from "./features";

/**
 * Hardcoded acceptance gate for Insights prose. Every rule is a fact that can be
 * checked against the engine/Maia features; anything unverifiable is rejected.
 * The same gate scores teacher drafts and fine-tuned student generations.
 */
export interface CheckResult { ok: boolean; reasons: string[]; words: number }
export const WORDS = { min: 40, max: 160 } as const;

const SAN = /(?<![\w])(?:O-O-O|O-O|[KQRBN][a-h]?[1-8]?x?[a-h][1-8]|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8]=[QRBN])[+#]?(?![\w-])/g;
const SQUARE = /(?<![\w])[a-h][1-8](?![\w])/g;
const PIECE_ON = /\b(king|queen|rook|bishop|knight|pawn)s?\s+(?:on|from|at)\s+([a-h][1-8])\b/gi;
const SQUARE_PIECE = /\b([a-h][1-8])[- ](king|queen|rook|bishop|knight|pawn)\b/gi;
const BANNED: [RegExp, string][] = [
  [/\b(stockfish|maia|lc0|engines?|centipawns?|depth|the information|the notes)\b/i, "mentions tooling or the prompt"],
  [/\d+(?:\.\d+)?\s?%|\bpercent\b/i, "quotes a percentage"],
  [/(?<![\w])[+\-\u2212]\d+(?:\.\d+)?\b/, "quotes a numeric evaluation"],
  [/^\s*(?:[-*#>]|\d+[.)])\s/m, "uses list or heading markup"],
  [/\*\*|__|`/, "uses markdown"],
  [/\b\d+\.{1,3}\s?(?:[KQRBN]?[a-h]|O-O)/, "uses move numbers"],
];
const PIECES: Record<string, string> = { king: "k", queen: "q", rook: "r", bishop: "b", knight: "n", pawn: "p" };
const strip = (san: string) => san.replace(/[+#!?]+$/, "");
const sentences = (text: string) => text.split(/(?<=[.!?])\s+/);

interface Allowed { moves: Set<string>; squares: Set<string>; placements: Set<string>; mate: boolean }
function allowed(f: InsightFeatures): Allowed {
  const moves = new Set<string>(), squares = new Set<string>(), placements = new Set<string>();
  const place = (p: Position) => { for (const piece of p.pieces()) { squares.add(piece.square); placements.add(`${piece.type}@${piece.square}`); } };
  const walk = (fen: string, pvUci: string[], pvSan: string[]) => {
    pvSan.forEach(s => moves.add(strip(s)));
    // A line that cannot be replayed adds its moves but no squares, rather than failing the whole check.
    try {
      let p = Position.fromStrictFen(fen);
      for (const uci of pvUci) { squares.add(uci.slice(0, 2)); squares.add(uci.slice(2, 4)); p = p.play(uci); place(p); }
    } catch { /* stop at the first unplayable move */ }
  };
  place(Position.fromStrictFen(f.fen));
  for (const line of f.lines) walk(line.fen ?? f.fen, line.pvUci, line.pvSan);
  for (const m of f.human?.moves ?? []) { moves.add(strip(m.san)); squares.add(m.uci.slice(0, 2)); squares.add(m.uci.slice(2, 4)); }
  if (f.lastMove) { moves.add(strip(f.lastMove.san)); squares.add(f.lastMove.uci.slice(0, 2)); squares.add(f.lastMove.uci.slice(2, 4)); place(Position.fromStrictFen(f.lastMove.fenBefore)); }
  if (f.threat) walk(f.threat.fen, f.threat.pvUci, f.threat.pvSan);
  for (const fact of f.facts) { fact.squares.forEach(s => squares.add(s)); for (const m of fact.text.matchAll(SAN)) moves.add(strip(m[0])); }
  const mate = f.eval.mate !== null || f.lines.some(l => l.mate !== null || l.pvSan.some(s => s.endsWith("#")))
    || !!f.threat?.pvSan.some(s => s.endsWith("#")) || f.facts.some(x => /mate/i.test(x.text));
  return { moves, squares, placements, mate };
}

/** A side's winning chances (0-100) under one score; White-perspective scores, as everywhere. */
const edgeFor = (score: InsightScore, side: "White" | "Black") => {
  if (score.mate !== null && score.mate !== 0) return (score.mate > 0) === (side === "White") ? 100 : 0;
  return side === "White" ? score.winPct : 100 - score.winPct;
};
const CLAIMS: { re: RegExp; min: number; label: string }[] = [
  { re: /\b(White|Black)\b[^.;]{0,40}?\b(?:is (?:completely |simply |totally )?(?:winning|won)|wins the game|has a (?:winning|decisive|crushing) |is (?:crushing|dominating))/g, min: 75, label: "winning" },
  { re: /\b(White|Black)\b[^.;]{0,40}?\b(?:is (?:clearly |much |slightly |a bit |somewhat )?better|stands better|has (?:the|an?) (?:upper hand|advantage|edge|initiative)|is in control)/g, min: 55, label: "better" },
  { re: /\b(White|Black)\b[^.;]{0,25}?\b(?:is (?:losing|lost|in (?:big |serious )?trouble)|is worse)/g, min: -1, label: "losing" },
];

export function checkInsight(text: string, f: InsightFeatures): CheckResult {
  const reasons: string[] = [], trimmed = text.trim(), words = trimmed ? trimmed.split(/\s+/).length : 0;
  if (words < WORDS.min || words > WORDS.max) reasons.push(`length ${words} words (want ${WORDS.min}-${WORDS.max})`);
  for (const [re, why] of BANNED) if (re.test(trimmed)) reasons.push(why);
  const a = allowed(f);

  const sanSpans: [number, number][] = [];
  for (const m of trimmed.matchAll(SAN)) {
    sanSpans.push([m.index, m.index + m[0].length]);
    if (!a.moves.has(strip(m[0]))) reasons.push(`move ${m[0]} is not in the lines or candidates`);
  }
  for (const m of trimmed.matchAll(SQUARE)) {
    if (sanSpans.some(([s, e]) => m.index >= s && m.index < e)) continue;
    if (!a.squares.has(m[0])) reasons.push(`square ${m[0]} plays no part in the position or lines`);
  }
  for (const m of [...trimmed.matchAll(PIECE_ON)].map(m => [m[1]!, m[2]!]).concat([...trimmed.matchAll(SQUARE_PIECE)].map(m => [m[2]!, m[1]!])))
    if (!a.placements.has(`${PIECES[m[0]!.toLowerCase()]}@${m[1]}`)) reasons.push(`no ${m[0]!.toLowerCase()} is on ${m[1]} in the position or lines`);

  const best = strip(f.lines[0]!.san);
  // A bare pawn push ("b5") reads like a square, so SAN alone cannot find it: match it literally.
  const namesBest = [...trimmed.matchAll(SAN)].some(m => strip(m[0]) === best)
    || (/^[a-h][1-8]$/.test(best) && new RegExp(`(?<![\\w])${best}[+#]?(?![\\w])`).test(trimmed));
  if (!namesBest) reasons.push(`does not name the best move ${f.lines[0]!.san}`);
  if (/\b(?:mate|mates|mated|checkmate|mating)\b/i.test(trimmed) && !a.mate) reasons.push("mentions mate without a mating line");

  // A claim may describe the position itself or, in a sentence that names an alternative,
  // the position after that alternative: it must agree with at least one of those scores.
  for (const sentence of sentences(trimmed)) {
    const named = new Set([...sentence.matchAll(SAN)].map(m => strip(m[0])));
    // Lines that start elsewhere (positions Luna asked the engine about) are what a reply discusses: their scores always count.
    const scores = [f.eval, ...f.lines.slice(1).filter(l => l.fen !== undefined || named.has(strip(l.san)))];
    for (const claim of CLAIMS) for (const m of sentence.matchAll(claim.re)) {
      const side = m[1] as "White" | "Black";
      if (!scores.some(score => { const edge = edgeFor(score, side); return claim.min < 0 ? edge <= 45 : edge >= claim.min; }))
        reasons.push(`says ${side} is ${claim.label} but the assessment disagrees`);
    }
    if (/\b(?:position|game|it) is (?:roughly |about |dead )?(?:equal|level|balanced)\b/i.test(sentence) && !scores.some(score => Math.max(score.winPct, 100 - score.winPct) < 70 && score.mate === null))
      reasons.push("calls a decided position equal");
  }

  const humanTop = f.human?.moves[0] ? strip(f.human.moves[0].san) : undefined;
  const bestProb = f.human?.moves.find(m => strip(m.san) === best)?.prob ?? 0;
  for (const sentence of sentences(trimmed)) {
    const sans = [...sentence.matchAll(SAN)].map(m => strip(m[0]));
    if (/\b(?:most (?:players|people)|(?<!(?:second|third|next) )most (?:popular|common)|(?:the )?(?:usual|typical|natural) (?:choice|reply|move))\b/i.test(sentence) && sans.length && (!humanTop || !sans.includes(humanTop)))
      reasons.push("credits a move as most popular that is not the top human choice");
  }
  if (/\b(?:hard|difficult|tough|tricky) to (?:find|spot|see)|easy to (?:miss|overlook)|few players\b/i.test(trimmed) && (!f.human || (!f.human.flags.includes("hard_to_find") && bestProb >= 15)))
    reasons.push("calls the best move hard to find without human evidence");
  // Above 1900 there is no human-move model, so nothing may be said about what players choose.
  if (!f.human && /\b(?:players?|people|popular|popularity|commonly|usual(?:ly)? (?:choice|reply|move))\b/i.test(trimmed))
    reasons.push("talks about what players choose, but there is no human-move data at this rating");
  return { ok: reasons.length === 0, reasons: [...new Set(reasons)], words };
}
