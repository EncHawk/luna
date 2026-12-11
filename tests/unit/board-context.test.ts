import { expect, test } from "bun:test";
import { Position } from "../../server/chess/position";
import { buildEvidencePacket } from "../../server/facts";
import { verificationContext } from "../../server/facts/narration";
import { postCheck } from "../../server/narrator/verify";
import { renderBrief, PROMPT_VERSION } from "../../server/narrator/prompts";
import { levels, renderTemplateNarration } from "../../server/narrator/levels";
import { checkDraft } from "../../server/narrator/explain";
import { factsFor } from "../../finetune/core";
import { evidencePacketSchema } from "../../shared/schemas";
import type { AnalysisResult, EvidencePacket, ExplainRequest } from "../../shared/types";
const request = (p: EvidencePacket): ExplainRequest => ({fen:p.position.fen,type:p.playedMove?"why_mistake":"why_best",level:"intermediate"});
const packet = (fen: string, line: string[] = []): EvidencePacket => {
  const p=Position.fromStrictFen(fen);let q=p;
  const moves=line.map(uci=>{const move=q.legalMoves().find(m=>m.uci===uci)!;q=q.play(uci);return move;});
  const score={cp:0,mate:null,winPct:50};
  const a:AnalysisResult={fen:p.fen(),depth:18,multipv:1,engine:"fixture",terminal:null,winner:null,score,evidence:null,lines:moves[0]?[{rank:1,move:moves[0],score,depth:18,pvUci:line,pvSan:moves.map(m=>m.san)}]:[]};
  return buildEvidencePacket(p,a);
};
const board=packet("4k3/8/8/3q4/8/8/8/3RK3 w - - 0 1",["d1d5","e8e7","e1e2"]);
const pin=packet("4r1k1/8/8/8/8/8/4N3/4K3 w - - 0 1");
function check(text:string,p=board){const r=request(p),{context,claims}=factsFor(p,r);return postCheck(text,p,claims,context).ok;}
for(const [truth,falsehood]of[
 ["White's rook is on d1.","White's rook is on d2."],
 ["There is a black queen on d5.","There is a white queen on d5."],
 ["The rook on d1 attacks the queen on d5.","The rook on d1 defends the queen on d5."],
 ["The rook on d1 has 1 defender.","The rook on d1 has 2 defenders."],
 ["The queen on d5 is hanging.","The rook on d1 is hanging."],
 ["The queen on d5 is undefended.","The rook on d1 is undefended."],
 ["White is not in check.","White is in check."],
 ["White has one rook.","White has two rooks."],
 ["Black has 9 points of material.","Black has 8 points of material."],
 ["Black is 4 pawns ahead in material.","White is 4 pawns ahead in material."],
 ["Rxd5 captures the queen on d5.","Rxd5 captures the knight on d5."],
 ["After 1 plies of line 1, White's rook is on d5.","After 1 plies of line 1, Black has 9 points of material."],
 ["After 2 plies of line 1, Black's king is on e7.","After 4 plies of line 1, Black's king is on e7."],
] as const)test(`board-checked wording: ${truth}`,()=>{expect(check(truth)).toBe(true);expect(check(falsehood)).toBe(false);});
test("pin, checks and defence require the real piece identities and board",()=>{
 expect(check("The rook on e8 pins the knight on e2 to the king on e1.",pin)).toBe(true);
 expect(check("The rook on e8 pins the king on e1 to the knight on e2.",pin)).toBe(false);
 expect(check("The knight on e2 is pinned.",pin)).toBe(true);
 const inCheck=packet("4r1k1/8/8/8/8/8/8/4K3 w - - 0 1");
 expect(check("White is in check.",inCheck)).toBe(true);expect(check("Black is in check.",inCheck)).toBe(false);
 expect(check("The king on e1 protects the knight on e2.",pin)).toBe(true);
 expect(check("The king on e1 attacks the knight on e2.",pin)).toBe(false);
});
test("new prose cannot smuggle false clauses, invented evaluation, intent, moves or line order",()=>{
 for(const text of ["White's rook is on d1 and wins the game.","White's rook is on d1, so Black is lost.","White has 900 points of material.","You wanted to trap the queen.","The engine says White is winning by 20 points.","White plays Rd4.","Line 2: Rxd5 Ke7.","The continuation is Rxd5 Ke2 Ke7.","After 0 plies of line 5, White has one rook."])expect(check(text)).toBe(false);
 expect(check("The continuation is Rxd5 Ke7 Ke2.")).toBe(true);
 expect(check("Let's start with Rxd5. Then Black plays Ke7. Then White plays Ke2.")).toBe(true);
 expect(check("Let's start with Rxd5. Then White plays Ke2. Then Black plays Ke7.")).toBe(false);
});
test("all levels include complete deterministic root board; deeper levels include end positions",()=>{
 const r=request(board),{context,claims}=factsFor(board,r);
 for(const level of ["beginner","intermediate","advanced"] as const){
  const brief=renderBrief(board,claims,level,{...r,level},context);
  expect(brief).toContain(board.position.fen);expect(brief).toContain("White: Rd1 Ke1");expect(brief).toContain("Black: Qd5 Ke8");expect(brief).toContain("a=enemy attackers");
  expect(brief.includes("PV END BOARDS")).toBe(level!=="beginner");
  expect(renderBrief(board,claims,level,{...r,level},context)).toBe(brief);
  expect(PROMPT_VERSION).toBe("narrator.board-context.v3");
 }
 expect(levels.intermediate.plies).toBe(8);expect(levels.advanced.plies).toBe(12);
});
test("free introduction wording passes full gates, while missing concrete replies still fails",()=>{
 const r=request(board),{context,claims}=factsFor(board,r),template=renderTemplateNarration(board,r.level,claims,r,context);
 expect(checkDraft(template.replace("Let's start with Rxd5.","The engine recommends Rxd5."),board,r,claims,context).ok).toBe(true);
 expect(checkDraft("The engine recommends Rxd5.",board,r,claims,context).ok).toBe(false);
});
test("evidence retains a supplied 12-ply line instead of truncating at eight",()=>{
 const p=packet("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",["e2e4","e7e5","g1f3","b8c6","f1b5","a7a6","b5a4","g8f6","e1g1","f8e7","f1e1","b7b5"]);
 evidencePacketSchema.parse(p);expect(p.lines[0]!.pvUci).toHaveLength(12);
 expect(verificationContext(p).boardContext(12,1)).toContain("Line 1 after 12 plies");
 expect(check("After 12 plies of line 1, White's rook is on e1.",p)).toBe(true);
});
test("history context is replayed; last-move SAN is linkable and false history is rejected before analysis",async()=>{
 const root=Position.fromStrictFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"),p=packet(root.play("e2e4").fen(),["e7e5"]);
 p.lastMove={fenBefore:root.fen(),move:root.legalMoves().find(m=>m.uci==="e2e4")!};
 const ctx=verificationContext(p);expect(ctx.boardContext(3,1)).toContain("last move before FEN e4");
 expect(check("White just played e4.",p)).toBe(true);expect(check("Black just played e4.",p)).toBe(false);
 expect(ctx.moveRefs("White just played e4.").moveRefs[0]!.fenBefore).toBe(root.fen());
 const {evidenceFor}=await import("../../server/http/handlers/evidence");
 const analyzer={analyze(){throw new Error("Must not analyze false history");}} as unknown as import("../../server/engine/analyze").Analyzer;
 await expect(evidenceFor({fen:root.fen(),lastMove:{fenBefore:root.fen(),uci:"e2e4"}},analyzer,new AbortController().signal)).rejects.toThrow("Last move does not reach");
});
test("recognized false statements cannot borrow an old approved sentence at the wrong narrated ply",()=>{
 expect(check("Let's start with Rxd5. By this point, you have lost 9 pawns of material on balance.")).toBe(false);
 expect(check("Let's start with Rxd5. By this point, you have gained 9 pawns of material on balance.")).toBe(true);
 const checked=packet("3k4/8/8/3q4/8/8/8/3RK3 w - - 0 1",["d1d5","d8e8"]);
 expect(check("Rxd5+ gives check.",checked)).toBe(true);expect(check("Rxd5+ captures the pawn.",checked)).toBe(false);
 expect(check("After 1 plies of line 1, White has gained 9 points of material.",checked)).toBe(true);
});
test("capture wording can describe the last narrated move; en-passant capture squares stay exact",()=>{
 expect(check("Let's start with Rxd5. Rxd5 captures the queen. Black replies with Ke7.")).toBe(true);
 expect(check("Rxd5 captures the queen. Black replies with Ke7.")).toBe(true);
 expect(check("The rook on d1 is attacked by 1 defender.")).toBe(false);
 const ep=packet("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1",["e5d6"]);
 expect(check("exd6 captures the pawn on d5.",ep)).toBe(true);
 expect(check("exd6 captures the pawn on d6.",ep)).toBe(false);
});
test("free pawn move introductions and repeated scoped SAN retain exact playable move references",()=>{
 const p=packet("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",["e2e4","e7e5","g1f3"]),ctx=verificationContext(p);
 const text="The engine recommends e4. Black replies with e5. Then White plays Nf3.";
 expect(check(text,p)).toBe(true);const refs=ctx.moveRefs(text);expect(refs.unsupported).toEqual([]);expect(refs.moveRefs.map(r=>r.san)).toEqual(["e4","e5","Nf3"]);
 expect(refs.moveRefs[1]!.fenBefore).toBe(Position.fromStrictFen(p.position.fen).play("e2e4").fen());
 const repeated=packet(p.position.fen,["g1f3","g8f6","f3g1","f6g8","g1f3","g8f6"]);
 const scoped="After 4 plies of line 1, White plays Nf3.";expect(check(scoped,repeated)).toBe(true);
 let frame=Position.fromStrictFen(p.position.fen);for(const uci of repeated.lines[0]!.pvUci.slice(0,4))frame=frame.play(uci);
 expect(verificationContext(repeated).moveRefs(scoped).moveRefs[0]!.fenBefore).toBe(frame.fen());
});
test("forged move labels cannot become approved board prose",()=>{
 const forged=structuredClone(board);forged.lines[0]!.move.san="dragon";
 expect(check("Instead, try dragon.",forged)).toBe(false);
});
