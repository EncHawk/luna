import type { EvidencePacket, MoveRef } from "../../shared/types";
import { Position } from "../chess/position";

type Source = Omit<MoveRef, "id" | "start" | "end">;
/** Recompute every SAN and FEN; packet text is never authoritative. */
export function moveSources(packet: EvidencePacket): Source[] {
  const sources: Source[] = [];
  const add = (fen: string, line: string[], role: MoveRef["role"]) => {
    try {
      let p = Position.fromStrictFen(fen);
      const steps = line.map(uci => { const move = p.legalMoves().find(m => m.uci === uci); if (!move) throw new Error("Illegal evidence line"); const before = p.fen(); p = p.play(uci); return { san: move.san, fen: before }; });
      for (let i = 0; i < steps.length; i++) sources.push({ san: steps[i]!.san, fenBefore: steps[i]!.fen, line: line.slice(i), lineSan: steps.slice(i).map(s => s.san), role: role === "played" && i > 0 ? "refutation" : role });
    } catch { /* Incomplete or illegal evidence cannot produce a move link. */ }
  };
  const fen = packet.position.fen, played = packet.playedMove;
  if (played) {
    add(fen, [played.move.uci, ...played.facts.refutation?.pvUci ?? []], "played");
    add(fen, [played.move.uci], "played");
  }
  if (played?.facts.refutation) {
    try { add(Position.fromStrictFen(fen).play(played.move.uci).fen(), played.facts.refutation.pvUci, "refutation"); } catch {}
  }
  for (const line of packet.lines) add(fen, line.pvUci, "better");
  for (const threat of Object.values(packet.threats)) if (threat.real && threat.fen) add(threat.fen, threat.pvUci ?? (threat.threatMove ? [threat.threatMove.uci] : []), "threat");
  for (const fact of [...packet.facts.w, ...packet.facts.b]) if ("move" in fact.data) add(fen, [fact.data.move.uci], "better");
  return sources;
}

// Bare pawn SAN can also be a square in a position fact. Those location mentions are not moves.
export const moveTokens = (text: string) => [...text.matchAll(/\b(?:[KQRBN][a-h1-8]{0,2}x?[a-h][1-8](?:=[QRBN])?|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?|O-O(?:-O)?)[+#]?(?![\w=+#])/g)]
  .filter(m => {
    if (m[0].length > 2) return true;
    const before = text.slice(0, m.index), sentence = before.slice(Math.max(before.lastIndexOf("."), before.lastIndexOf("!"), before.lastIndexOf("?")) + 1);
    if (/\b(?:on|at|from|to|square|pawn)\s+$/i.test(before)) return false;
    // A bare square is SAN only in move prose or a supplied SAN list, not a fact's target list.
    return !sentence.trim() || /\b(?:play(?:s|ed)?|try|start with|allows|threat(?:ens)?|move|choice|Line \d+:)\b/i.test(sentence)
      || /^\s*(?:\d+\.*\s*)?$/.test(sentence);
  });

export function buildMoveRefs(text: string, packet: EvidencePacket): { moveRefs: MoveRef[]; unsupported: string[] } {
  const sources = moveSources(packet), moveRefs: MoveRef[] = [], unsupported: string[] = [];
  let previous: Source | undefined;
  for (const token of moveTokens(text)) {
    const start = token.index!, candidates = sources.filter(s => s.san === token[0]);
    const between = previous && moveRefs.length ? text.slice(moveRefs.at(-1)!.end, start) : "";
    const follows = previous && (!/[.!?]/.test(between) || /Then:|Look at the reply:/.test(between)) ? candidates.find(s => s.fenBefore === Position.fromStrictFen(previous!.fenBefore).play(previous!.line[0]!).fen()) : undefined;
    const context = text.slice(Math.max(0, start - 65), start);
    const role = /^ is the engine.s first choice/.test(text.slice(start + token[0].length)) ? "better" : /\b(?:instead|better|first choice|try|start with)\b/i.test(context) ? "better" : /\bthreat(?:ens)?\b/i.test(context) ? "threat" : /\b(?:reply|allows|answers|responds)\b/i.test(context) ? "refutation" : /\b(?:played|your move)\b/i.test(context) ? "played" : undefined;
    const candidate = follows ?? candidates.find(s => s.role === role) ?? candidates[0];
    if (!candidate) { unsupported.push(token[0]); continue; }
    moveRefs.push({ ...candidate, id: `move-${moveRefs.length + 1}`, start, end: start + token[0].length }); previous = candidate;
  }
  return { moveRefs, unsupported };
}
