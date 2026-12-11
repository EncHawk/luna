import type { EvidencePacket } from "../../shared/types";
import { Position } from "../chess/position";
import { attacks } from "../chess/attacks";
import { hangingFacts } from "./hanging";
import { lineFacts } from "./tactics";
import { moveSources, moveTokens } from "./move-refs";
import { pieceAt, pieceNames, replay } from "./board-context";

const name = "(pawn|knight|bishop|rook|queen|king)", sq = "([a-h][1-8])";
const actor = `(?:the )?(?:(white|black)(?:'s)? )?${name} (?:on|at) ${sq}`;
const match = (pattern: string, text: string) => new RegExp(`^${pattern}$`, "i").exec(text);
const number = (s: string) => ({ one:1,two:2,three:3,four:4,five:5,six:6,seven:7,eight:8,nine:9 } as Record<string,number>)[s.toLowerCase()] ?? Number(s);

/** A bounded natural-language grammar, not a keyword validator. Each accepted clause
 * consumes the whole sentence and is checked against replayed boards/legal moves.
 * Anything outside this grammar is retried/falls back rather than guessed true. */
export function boardProseChecker(packet: EvidencePacket) {
  const root = Position.fromStrictFen(packet.position.fen), sources = moveSources(packet);
  const boards = new Map<string, Position>([["root", root]]);
  let current = root;
  let lastAction: { before: Position; san: string; uci: string } | undefined;
  const advance = (before: Position, uci: string) => { const move = before.legalMoves().find(m=>m.uci===uci)!; lastAction = { before, san: move.san, uci }; current = before.play(uci); };
  const actionBefore = (p: Position, san: string) => available(p,san) ? p : lastAction?.san===san && lastAction.before.play(lastAction.uci).fen()===p.fen() ? lastAction.before : undefined;
  const supplied = new Set([...packet.lines.flatMap(l=>l.pvUci), ...(packet.playedMove ? [packet.playedMove.move.uci, ...packet.playedMove.facts.refutation?.pvUci ?? []] : []), ...Object.values(packet.threats).flatMap(t=>t.pvUci??[])]);
  const available = (p: Position, san: string) => sources.find(s => supplied.has(s.line[0]!) && s.fenBefore === p.fen() && s.san === san);
  const boardAt = (ref: string, ply: number) => {
    const key = `${ref}:${ply}`; if (boards.has(key)) return boards.get(key)!;
    const line = ref === "refutation" ? packet.playedMove?.facts.refutation?.pvUci : packet.lines.find(l => l.rank === Number(ref))?.pvUci;
    if (!line) throw new Error("No supplied line");
    const fen = ref === "refutation" && packet.playedMove ? root.play(packet.playedMove.move.uci).fen() : root.fen();
    const p = replay(fen, line, ply); boards.set(key,p); return p;
  };
  const check = (input: string): boolean | null => {
    let text = input.trim().replace(/[.!?]$/, ""), p = current;
    // A scope applies to the entire following assertion, never to an arbitrary legal line.
    const scope = /^(?:At the start|In the root position),\s*/i.exec(text);
    if (scope) { p=root; text=text.slice(scope[0].length); }
    const afterPlayed = /^After (?:your move|the played move),\s*/i.exec(text);
    if (afterPlayed) { if(!packet.playedMove)return false; p=root.play(packet.playedMove.move.uci); text=text.slice(afterPlayed[0].length); }
    const after = /^After (\d+) (?:plies|half-moves) (?:of|in) (?:line ([1-5])|(the refutation)),\s*/i.exec(text);
    if (after) { try { p=boardAt(after[3]?"refutation":after[2]!,Number(after[1])); } catch {return false;} text=text.slice(after[0].length); }
    text = text.replace(/^(?:Notice that|Look:|Here,|Now,)\s*/i, "");
    let m: RegExpExecArray | null;
    if ((m=/^(White|Black) (?:just played|last played) (\S+)$/i.exec(text))) {
      const previous=packet.lastMove;if(!previous)return false;
      try { const prior=Position.fromStrictFen(previous.fenBefore);return prior.play(previous.move.uci).fen()===root.fen()&&prior.turn===(m[1]!.toLowerCase()==="white"?"w":"b")&&prior.legalMoves().find(move=>move.uci===previous.move.uci)?.san===m[2]; }catch{return false;}
    }
    // Move introductions identify their role; continuations must be the next supplied move.
    if ((m=/^(?:You (?:played|chose)|Your move was) (\S+)$/i.exec(text))) {
      if(!packet.playedMove || m[1]!==root.legalMoves().find(move=>move.uci===packet.playedMove!.move.uci)?.san)return false;advance(root,packet.playedMove!.move.uci);return true;
    }
    if ((m=/^(?:Instead, (?:try|play)|A better move is|The engine recommends|Let's start with) (\S+)$/i.exec(text))) {
      const best=packet.lines[0];if(!best||m[1]!==root.legalMoves().find(move=>move.uci===best.move.uci)?.san)return false;advance(root,best.move.uci);return true;
    }
    if ((m=/^(?:Then:?\s*)?(?:Look at the reply:\s*)?(White|Black) (?:plays|can play|replies with|responds with) (\S+)(?:, (?:giving check|moving the (?:pawn|knight|bishop|rook|queen|king)|capturing the (?:pawn|knight|bishop|rook|queen)|delivering checkmate))?$/i.exec(text))) {
      const source=available(p,m[2]!);if(!source||p.turn!==(m[1]!.toLowerCase()==="white"?"w":"b"))return false;
      const move=p.legalMoves().find(move=>move.san===m![2]);if(!move)return false;
      if(/delivering checkmate$/i.test(text)&&!move.flags.includes("mate"))return false;
      if(/giving check$/i.test(text)&&!move.flags.includes("check"))return false;
      const captured=/capturing the (\w+)$/i.exec(text);if(captured&&pieceNames[move.captured??""]!==captured[1]!.toLowerCase())return false;
      const moving=/moving the (\w+)$/i.exec(text);if(moving&&pieceNames[p.pieces().find(piece=>piece.square===move.from)!.type]!==moving[1]!.toLowerCase())return false;
      advance(p,move.uci);return true;
    }
    // A compact complete sequence is checked for order and legal root, not SAN vocabulary alone.
    if ((m=/^(?:The line is|The continuation is|Line ([1-5]):)\s*(.+)$/i.exec(text))) {
      const sans=m[2]!.split(/\s+/);if(!sans.length)return false;
      const candidates=[...packet.lines.filter(l=>!m![1]||l.rank===Number(m![1])).map(l=>({fen:root.fen(),line:l.pvUci})),...(!m[1]&&packet.playedMove?.facts.refutation?[{fen:root.play(packet.playedMove.move.uci).fen(),line:packet.playedMove.facts.refutation.pvUci}]:[])];
      return candidates.some(c=>{try{let q=Position.fromStrictFen(c.fen);for(const [i,san]of sans.entries()){if(!c.line[i])return false;const move=q.legalMoves().find(move=>move.uci===c.line[i]);if(move?.san!==san)return false;q=q.play(move.uci);}current=q;return true;}catch{return false;}});
    }
    if ((m=match(`(?:The )?${name} (?:is|sits|stands) (?:on|at) ${sq}`,text))) return !!pieceAt(p,m[2]!,m[1]!);
    if ((m=match(`${actor} (?:is|sits|stands) (?:on|at) ${sq}`,text))) {
      return !!pieceAt(p,m[3]!,m[2]!,m[1]) && m[3]===m[4];
    }
    if ((m=match(`(?:There is |You have )?(?:a |the )?(white|black)(?:'s)? ${name} (?:on|at) ${sq}`,text))) return !!pieceAt(p,m[3]!,m[2]!,m[1]);
    if ((m=match(`(White|Black)(?:'s)? ${name} (?:is|sits|stands) (?:on|at) ${sq}`,text))) return !!pieceAt(p,m[3]!,m[2]!,m[1]);
    if ((m=match(`${actor} (attacks|guards|defends|protects) ${actor}`,text))) {
      const a=pieceAt(p,m[3]!,m[2]!,m[1]),b=pieceAt(p,m[7]!,m[6]!,m[5]);
      return !!a&&!!b&&(m[4]!.toLowerCase()==="attacks"?a.color!==b.color:a.color===b.color)&&attacks(p.pieces(),a.square,b.square);
    }
    if ((m=match(`${actor} (?:is|is currently) (hanging|undefended|attacked|under attack|pinned)`,text))) {
      const piece=pieceAt(p,m[3]!,m[2]!,m[1]);if(!piece)return false;
      const property=m[4]!.toLowerCase();
      if(property==="hanging")return hangingFacts(p).some(f=>f.squares.includes(piece.square));
      if(property==="undefended")return p.defenders(piece.square).length===0;
      if(property==="pinned")return lineFacts(p).some(f=>f.type==="pin"&&f.data.pinned===piece.square);
      return p.attackers(piece.square,piece.color==="w"?"b":"w").length>0;
    }
    if ((m=match(`${actor} (?:has|is attacked by) (\\d+) (attackers?|defenders?)`,text))) {
      const piece=pieceAt(p,m[3]!,m[2]!,m[1]);if(!piece)return false;
      if (/is attacked by/i.test(text) && !m[5]!.toLowerCase().startsWith("attacker")) return false;
      return (m[5]!.toLowerCase().startsWith("attacker")?p.attackers(piece.square,piece.color==="w"?"b":"w"):p.defenders(piece.square)).length===Number(m[4]);
    }
    if ((m=match(`${actor} pins ${actor} to ${actor}`,text))) {
      const a=pieceAt(p,m[3]!,m[2]!,m[1]),b=pieceAt(p,m[6]!,m[5]!,m[4]),c=pieceAt(p,m[9]!,m[8]!,m[7]);
      return !!a&&!!b&&!!c&&lineFacts(p).some(f=>f.type==="pin"&&f.data.pinner===a.square&&f.data.pinned===b.square&&f.data.target===c.square);
    }
    if ((m=/^(White|Black)(?:'s king)? (?:is|is currently) (not )?in check$/i.exec(text))) {
      const side=m[1]!.toLowerCase()==="white"?"w":"b",king=p.pieces().find(piece=>piece.color===side&&piece.type==="k");
      return !!king&&(p.attackers(king.square,side==="w"?"b":"w").length>0)===!m[2];
    }
    if ((m=match(`(White|Black) has (\\d+|one|two|three|four|five|six|seven|eight|nine) ${name}s?`,text))) return p.material().counts[m[1]!.toLowerCase()==="white"?"w":"b"][Object.keys(pieceNames).find(k=>pieceNames[k]===m![3]!.toLowerCase()) as "p"]===number(m[2]!);
    if ((m=/^(White|Black) has (\d+) (?:points|pawns) of material$/i.exec(text))) return p.material()[m[1]!.toLowerCase()==="white"?"white":"black"]===Number(m[2]);
    if ((m=/^(White|Black) is (\d+) (?:points|pawns) (ahead|behind)(?: in material)?$/i.exec(text))) return p.material().balance*(m[1]!.toLowerCase()==="white"?1:-1)*(m[3]!.toLowerCase()==="ahead"?1:-1)===Number(m[2]);
    if ((m=/^By this point, you have (gained|lost) (\d+) pawns of material on balance$/i.exec(text))) return (p.material().balance-root.material().balance)*(packet.position.turn==="w"?1:-1)*(m[1]!.toLowerCase()==="gained"?1:-1)===Number(m[2]);
    if ((m=/^(White|Black) (?:has )?(?:gained|lost) (\d+) (?:points|pawns) of material(?: on balance)?$/i.exec(text))) return (p.material().balance-root.material().balance)*(m[1]!.toLowerCase()==="white"?1:-1)*(/\blost\b/i.test(text)?-1:1)===Number(m[2]);
    if (/^Material is (?:equal|level)$/i.test(text)) return p.material().balance===0;
    if ((m=/^(\S+) (?:captures|takes) (?:the |a )?(pawn|knight|bishop|rook|queen)(?: on ([a-h][1-8]))?$/i.exec(text))) {
      const before=actionBefore(p,m[1]!);if(!before)return false;const move=before.legalMoves().find(move=>move.san===m![1]);
      if(!move||pieceNames[move.captured??""]!==m[2]!.toLowerCase())return false;
      const capturedSquare=move.flags.includes("enPassant") ? move.to[0]!+move.from[1]! : move.to;
      if(m[3]&&capturedSquare!==m[3])return false;
      if(before===p)advance(p,move.uci);return true;
    }
    if ((m=/^(\S+) (?:gives|is) check$/i.exec(text))) { const before=actionBefore(p,m[1]!); const move=before?.legalMoves().find(move=>move.san===m![1]&&move.flags.includes("check")); if(!before||!move)return false;if(before===p)advance(p,move.uci);return true; }
    if (/^(?:There is |We have )?(?:no |a )?checkmate$/i.test(text)) return p.status().checkmate===!/^.*\bno\b/i.test(text);
    return null;
  };
  return Object.assign(check, { atRoot: () => current.fen() === root.fen() });
}

/** Require the concrete supplied line in order while permitting checked wording around it. */
export function walkthroughCovered(text: string, packet: EvidencePacket, assessing: boolean, plies: number) {
  const tokens=moveTokens(text).map(t=>t[0]),played=packet.playedMove,best=packet.lines[0];
  const required=assessing&&played?[played.move.san,...(played.facts.refutation?.pvSan.slice(0,plies)??[]),...(best&&best.move.uci!==played.move.uci?[best.move.san]:[])]:best?best.pvSan.slice(0,plies):[];
  let cursor=0;
  return required.every(san=>{const i=tokens.indexOf(san,cursor);if(i<0)return false;cursor=i+1;return true;});
}
