import type { EvidencePacket, MoveRef } from "../../shared/types";
import { Position } from "../chess/position";

type Source = Omit<MoveRef, "id" | "start" | "end">;
/** Recompute every SAN and FEN; packet text is never authoritative. */
/** `extra` adds moves the packet does not carry (for example the moves human players choose). */
export function moveSources(packet: EvidencePacket, extra: { fen: string; line: string[]; role: MoveRef["role"] }[] = []): Source[] {
  const sources: Source[] = [];
  const add = (fen: string, line: string[], role: MoveRef["role"]) => {
    try {
      let p = Position.fromStrictFen(fen);
      const steps = line.map(uci => { const move = p.legalMoves().find(m => m.uci === uci); if (!move) throw new Error("Illegal evidence line"); const before = p.fen(); p = p.play(uci); return { san: move.san, fen: before }; });
      for (let i = 0; i < steps.length; i++) sources.push({ san: steps[i]!.san, fenBefore: steps[i]!.fen, line: line.slice(i), lineSan: steps.slice(i).map(s => s.san), role: role === "played" && i > 0 ? "refutation" : role });
    } catch { /* Incomplete or illegal evidence cannot produce a move link. */ }
  };
  const fen = packet.position.fen, played = packet.playedMove;
  if (packet.lastMove) {
    try { if (Position.fromStrictFen(packet.lastMove.fenBefore).play(packet.lastMove.move.uci).fen() === fen) add(packet.lastMove.fenBefore, [packet.lastMove.move.uci, ...packet.lines[0]?.pvUci ?? []], "played"); } catch {}
  }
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
  for (const item of extra) add(item.fen, item.line, item.role);
  return sources;
}

// Bare pawn SAN can also be a square in a position fact. Those location mentions are not moves.
export const moveTokens = (text: string) => [...text.matchAll(/\b(?:[KQRBN][a-h1-8]{0,2}x?[a-h][1-8](?:=[QRBN])?|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][1-8](?:=[QRBN])?|O-O(?:-O)?)[+#]?(?![\w=+#])/g)]
  .filter(m => {
    if (m[0].length > 2) return true;
    const before = text.slice(0, m.index), sentence = before.slice(Math.max(before.lastIndexOf("."), before.lastIndexOf("!"), before.lastIndexOf("?")) + 1);
    if (/\b(?:on|at|from|to|square|pawn)\s+$/i.test(before)) return false;
    // A bare square is SAN only in move prose or a supplied SAN list, not a fact's target list.
    return !sentence.trim() || /\b(?:play(?:s|ed)?|chose|recommends|replies|responds|continuation|line is|try|start with|allows|threat(?:ens)?|move|choice|Line \d+:)\b/i.test(sentence)
      || /^\s*(?:\d+\.*\s*)?$/.test(sentence);
  });

export function buildMoveRefs(text: string, packet: EvidencePacket, extra: Parameters<typeof moveSources>[1] = []): { moveRefs: MoveRef[]; unsupported: string[] } {
  const sources = moveSources(packet, extra), moveRefs: MoveRef[] = [], unsupported: string[] = [];
  let previous: Source | undefined;
  let currentFen = packet.position.fen;
  for (const token of moveTokens(text)) {
    const start = token.index!, candidates = sources.filter(s => s.san === token[0]);
    const sentenceStart = Math.max(text.lastIndexOf(".",start-1),text.lastIndexOf("!",start-1),text.lastIndexOf("?",start-1))+1;
    const sentence = text.slice(sentenceStart,start);
    const role = /^ is the engine.s first choice/.test(text.slice(start + token[0].length)) ? "better" : /\b(?:instead|better|first choice|recommends|try|start with)\b/i.test(sentence) ? "better" : /\bthreat(?:ens)?\b/i.test(sentence) ? "threat" : /\b(?:reply|replies|allows|answers|responds)\b/i.test(sentence) ? "refutation" : /\b(?:played|chose|your move)\b/i.test(sentence) ? "played" : undefined;
    let scopedFen: string | undefined;
    const scope = /^\s*After (\d+) (?:plies|half-moves) (?:of|in) (?:line ([1-5])|(the refutation)),/i.exec(sentence);
    try {
      if (scope) {
        const refutation = !!scope[3], line = refutation ? packet.playedMove?.facts.refutation?.pvUci : packet.lines.find(l=>l.rank===Number(scope[2]))?.pvUci;
        if (!line || Number(scope[1]) > line.length) throw new Error("Missing referenced ply");
        let p = Position.fromStrictFen(packet.position.fen);
        if (refutation && packet.playedMove) p=p.play(packet.playedMove.move.uci);
        for (const uci of line.slice(0,Number(scope[1]))) p=p.play(uci);
        scopedFen=p.fen();
      } else if (/^\s*(?:At the start|In the root position),/i.test(sentence)) scopedFen=packet.position.fen;
      else if (/^\s*After (?:your move|the played move),/i.test(sentence) && packet.playedMove) scopedFen=Position.fromStrictFen(packet.position.fen).play(packet.playedMove.move.uci).fen();
      else if (/\b(?:just played|last played)\s+$/i.test(sentence) && packet.lastMove) scopedFen=packet.lastMove.fenBefore;
      else if (role === "better" || /\b(?:You played|You chose|Your move was)\s+$/i.test(sentence)) scopedFen=packet.position.fen;
    } catch { unsupported.push(token[0]); continue; }
    const frame = scopedFen ?? currentFen;
    const candidate = candidates.find(s=>s.fenBefore===frame && (!role || s.role===role))
      ?? candidates.find(s=>s.fenBefore===frame)
      ?? (scopedFen ? undefined : previous?.san===token[0] ? previous : candidates.find(s=>s.role===role) ?? candidates.find(s=>s.fenBefore===packet.position.fen) ?? candidates[0]);
    if (!candidate) { unsupported.push(token[0]); continue; }
    moveRefs.push({ ...candidate, id: `move-${moveRefs.length + 1}`, start, end: start + token[0].length }); previous = candidate;
    currentFen = Position.fromStrictFen(candidate.fenBefore).play(candidate.line[0]!).fen();
  }
  return { moveRefs, unsupported };
}
