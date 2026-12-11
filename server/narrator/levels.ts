import type { Claim, EvidencePacket, ExplainRequest, Level } from "../../shared/types";
import type { VerificationContext } from "../facts/narration";
export const levels = {
  beginner: { words: 90, lines: 1, plies: 3, style: "Use piece names. Define a fork as attacking two targets, a pin as restricting a piece shielding a more valuable target, and check as an attack on the king on first use." },
  intermediate: { words: 200, lines: 2, plies: 8, style: "Use tactical and positional terms without definitions." },
  advanced: { words: 280, lines: 3, plies: 12, style: "Structure, plans and supplied evaluation numbers are allowed." },
} as const;
export const wordCount = (text: string) => text.trim() ? text.trim().split(/\s+/).length : 0;
export function withinLimit(text: string, level: Level, limit: number = levels[level].words): string {
  let result = "";
  for (const sentence of text.split(/(?<=[.!?])\s+|\n+/).filter(Boolean)) {
    if (wordCount(`${result} ${sentence}`) > limit) break;
    result += (result ? " " : "") + sentence;
  }
  return result;
}
export function claimSentence(claim: Claim, level: Level) {
  let text = claim.text;
  if (level === "beginner") text = text.replace(/\bforks\b/, "forks (attacks two targets at once)").replace(/\bpins\b/, "pins (restricts a piece shielding a more valuable target)").replace(/gives check\b/, "gives check (attacks the king)");
  return text;
}
export function renderHybridNarration(claims: Claim[], level: Level): string {
  return withinLimit(claims.filter(c => c.status === "verified").map(c => claimSentence(c, level)).join(" "), level, levels[level].words - 40);
}
export function renderTemplateNarration(packet: EvidencePacket, level: Level, claims: Claim[], request: ExplainRequest | undefined, context: VerificationContext): string {
  const { movePurpose, walkLine, lineOutcome, afterMoveFen } = context;
  const guide = levels[level], verified = claims.filter(c => c.status === "verified");
  const played = packet.playedMove, best = packet.lines[0];
  const sentences: string[] = [];
  if (request?.type === "threat") {
    const threat = verified.find(c => c.type === "threatens");
    sentences.push(threat?.text ?? (packet.threats.threatBefore.skipped ? `The threat probe was skipped (${packet.threats.threatBefore.skipped.replaceAll("_", " ")}).` : "No real threat was found by the supplied probe."));
  }
  const assessing = played && (request?.type === "why_mistake" || request?.type === "why_good" || request?.type === "human_vs_engine");
  if (assessing && verified.some(c => c.type === "played_move")) {
    sentences.push(`You played ${played.move.san}.`, movePurpose(packet.position.fen, played.move.uci));
    const refutation = played.facts.refutation;
    if (refutation && verified.some(c => c.type === "refutes")) {
      const after = afterMoveFen(packet.position.fen, played.move.uci);
      const outcome = lineOutcome(packet.position.fen, [played.move.uci, ...refutation.pvUci], guide.plies + 1, packet.position.turn);
      sentences.push(...walkLine(after, refutation.pvUci, guide.plies), outcome || (played.winBefore > played.winAfter ? "The engine gives your move a lower expected score than its first choice." : ""));
    }
    // Reserve the ending before adding optional observations: the better move must be heard.
    const ending = best && best.move.uci !== played.move.uci && verified.some(c => c.type === "best_move")
      ? `Instead, try ${best.move.san}. ${movePurpose(packet.position.fen, best.move.uci)} ${verified.find(c => c.type === "best_move")!.text}`
      : verified.find(c => c.type === "played_move")!.text;
    const body = withinLimit(sentences.filter(Boolean).join(" "), level, guide.words - wordCount(ending));
    return `${body} ${ending}`;
  }
  if (request?.type === "compare") {
    sentences.push(...verified.filter(c => c.type === "compare_moves").map(c => c.text));
    for (const line of packet.lines.filter(l => request.moves?.includes(l.move.uci))) sentences.push(`Line ${line.rank}: ${line.pvSan.slice(0, guide.plies).join(" ")}.`);
  } else if (best && verified.some(c => c.type === "best_move")) {
    sentences.push(`Let's start with ${best.move.san}.`, movePurpose(packet.position.fen, best.move.uci));
    // First move is already named; replay the full PV for a correctly rooted continuation.
    const after = afterMoveFen(packet.position.fen, best.move.uci);
    sentences.push(...walkLine(after, best.pvUci.slice(1), guide.plies - 1), verified.find(c => c.type === "best_move")!.text);
  }
  const observation = verified.find(c => c.factId);
  if (observation) sentences.push(`At the start, ${claimSentence(observation, level)}`);
  const takeaway = "Takeaway: walk through the reply before you choose your move.";
  return `${withinLimit(sentences.filter(Boolean).join(" "), level, guide.words - wordCount(takeaway)) || "There is no verified continuation here."} ${takeaway}`;
}
