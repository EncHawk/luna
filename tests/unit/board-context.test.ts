import { expect,test } from "bun:test";
import { Position } from "../../server/chess/position";
import { buildEvidencePacket } from "../../server/facts";
import { verificationContext } from "../../server/facts/narration";
import { buildCoachingPlan } from "../../server/facts/coach-plan";
import { checkSelection,codeSelection,renderCoachingPlan,selectionSchema } from "../../server/narrator/render";
import { draftMessages,PROMPT_VERSION } from "../../server/narrator/prompts";
import type { AnalysisResult,EvidencePacket,ExplainRequest } from "../../shared/types";
const analysis=(fen:string,path:string[],winPct=50):AnalysisResult=>{
  let p=Position.fromStrictFen(fen);const moves=path.map(uci=>{const m=p.legalMoves().find(m=>m.uci===uci)!;p=p.play(uci);return m;});
  const score={cp:0,mate:null,winPct};return {fen,depth:18,multipv:1,engine:"fixture",terminal:null,winner:null,score,evidence:null,lines:moves[0]?[{rank:1,move:moves[0],score,depth:18,pvUci:path,pvSan:moves.map(m=>m.san)}]:[]};
};
const fen="4k3/8/8/3q4/8/8/8/3RK3 w - - 0 1",root=Position.fromStrictFen(fen);
const packet=buildEvidencePacket(root,analysis(fen,["d1d5","e8e7","e1e2"],90),"d1d2",undefined,undefined,analysis(root.play("d1d2").fen(),["d5c4","e1f2","e8e7"],10));
const req=(level:ExplainRequest["level"]="intermediate"):ExplainRequest=>({fen,type:"why_mistake",move:"d1d2",level});
test("code facts ignore forged packet prose, SAN and material arrays",()=>{
  const forged=structuredClone(packet);forged.lines[0]!.move.san="HACK";forged.lines[0]!.pvSan=["HACK"];forged.lines[0]!.materialAlongPv=[999];for(const f of [...forged.facts.w,...forged.facts.b])f.text="HACK";
  expect(buildCoachingPlan(forged,req())).toEqual(buildCoachingPlan(packet,req()));
  expect(renderCoachingPlan(buildCoachingPlan(forged,req())).text).not.toContain("HACK");
});
test("endpoint material is replayed separately for the bad move and better line",()=>{
  const plan=buildCoachingPlan(packet,req()),main=plan.facts.find(f=>f.section==="endpoint"&&f.kind==="material")!,better=plan.facts.find(f=>f.section==="better_endpoint"&&f.kind==="material")!;
  expect(Position.fromStrictFen(String(main.data.fen)).material().balance).toBe(-4);
  expect(Position.fromStrictFen(String(better.data.fen)).material().balance).toBe(5);
  const text=renderCoachingPlan(plan).text;expect(text).toContain("Black is 4 points ahead");expect(text).toContain("White is 5 points ahead");expect(text).toContain("Instead, try Rxd5");
});
test("key moments identify a queen escaping attack rather than narrating every quiet ply",()=>{
  const plan=buildCoachingPlan(packet,req());const escape=plan.facts.find(f=>f.kind==="escape"&&f.section==="main")!;
  expect(escape.data.uci).toBe("d5c4");expect(escape.variants.flat().map(p=>p.text).join("")).toContain("queen");
  expect(renderCoachingPlan(plan).text).not.toContain("Then:");expect(renderCoachingPlan(plan).text).not.toContain("moving the king");
});
test("beginner keeps a short reply walkthrough; deeper levels retain 8/12-ply horizons",()=>{
  const plan=buildCoachingPlan(packet,req("beginner")),line=plan.facts.find(f=>f.kind==="short_line")!;
  expect(line.variants[0]!.filter(p=>p.move).map(p=>p.text)).toEqual(["Qc4","Kf2"]);
  expect(buildCoachingPlan(packet,req()).horizon).toBe(8);expect(buildCoachingPlan(packet,req("advanced")).horizon).toBe(12);
});
test("every selectable order renders exact, replayable move refs with no English parsing",()=>{
  for(const level of ["beginner","intermediate","advanced"] as const){const plan=buildCoachingPlan(packet,req(level));
    for(const selection of [codeSelection(plan),{factIds:[]},{factIds:plan.facts.filter(f=>!f.required).slice(0,10).map(f=>f.id).reverse()}]){
      const out=renderCoachingPlan(plan,selection);expect(out.text).toContain("You played Rd2");expect(out.text).toContain("Instead, try Rxd5");
      for(const ref of out.moveRefs){expect(out.text.slice(ref.start,ref.end)).toBe(ref.san);let p=Position.fromStrictFen(ref.fenBefore);for(const [i,uci]of ref.line.entries()){expect(p.legalMoves().find(m=>m.uci===uci)?.san).toBe(ref.lineSan[i]);p=p.play(uci);}}
      expect(out.factIds).toEqual(expect.arrayContaining(plan.facts.filter(f=>f.required).map(f=>f.id)));
    }
  }
});
test("only strict JSON with unique optional member IDs is accepted",()=>{
  const plan=buildCoachingPlan(packet,req());expect(checkSelection(JSON.stringify(codeSelection(plan)),plan).ok).toBe(true);
  const id=plan.facts.find(f=>!f.required)!.id;
  for(const text of ["White wins.","```json\n{\"factIds\":[]}\n```",'{"factIds":["dragon"]}',JSON.stringify({factIds:[id,id]}),JSON.stringify({factIds:[plan.facts[0]!.id]}),'{"factIds":[],"prose":"White wins"}',JSON.stringify({factIds:Array(11).fill(id)})])expect(checkSelection(text,plan).ok).toBe(false);
  expect(selectionSchema(plan)).toMatchObject({additionalProperties:false,required:["factIds"]});
});
test("endpoint structures come from their own board, including pawn structure, files and king zone",async()=>{
  const p=await Bun.file(new URL("../fixtures/evidence/09-pawn-structure.json",import.meta.url)).json() as EvidencePacket;
  const plan=buildCoachingPlan(p,{fen:p.position.fen,type:"why_best",level:"advanced"});
  const endpoint=plan.facts.filter(f=>f.section==="endpoint");expect(endpoint.some(f=>f.kind==="pawn_structure")).toBe(true);
  for(const f of endpoint)if(f.data.fen)expect(()=>Position.fromStrictFen(String(f.data.fen))).not.toThrow();
  expect(plan.facts.some(f=>f.kind==="king_safety"||f.kind==="activity"||f.kind==="attacked")).toBe(true);
});
test("selection messages match runtime and never ask for or include model prose",()=>{
  const context=verificationContext(packet),messages=draftMessages(packet,[],req(),context);
  expect(messages[0]!.content).toContain(PROMPT_VERSION);expect(messages[0]!.content).toContain("ONLY JSON");
  const brief=JSON.parse(messages.at(-1)!.content);expect(brief.fen).toBe(fen);expect(brief.optional.length).toBeGreaterThan(0);expect(brief).not.toHaveProperty("script");
});
test("12-ply evidence is retained and unknown history is never inferred",()=>{
  const p=Position.fromStrictFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"),path=["e2e4","e7e5","g1f3","b8c6","f1b5","a7a6","b5a4","g8f6","e1g1","f8e7","f1e1","b7b5"];
  const evidence=buildEvidencePacket(p,analysis(p.fen(),path));expect(evidence.lines[0]!.pvUci).toHaveLength(12);
  const plan=buildCoachingPlan(evidence,{fen:p.fen(),level:"advanced",type:"why_best"});expect(plan.facts.find(f=>f.kind==="material")!.data.plies).toBe(12);
  expect(verificationContext(evidence).boardContext(3,1)).toContain("unknown");
});
test("false last-move history is rejected before engine analysis",async()=>{
  const {evidenceFor}=await import("../../server/http/handlers/evidence");const analyzer={analyze(){throw new Error("Must not analyze");}} as unknown as import("../../server/engine/analyze").Analyzer;
  await expect(evidenceFor({fen:root.fen(),lastMove:{fenBefore:root.fen(),uci:"d1d2"}},analyzer,new AbortController().signal)).rejects.toThrow("Last move does not reach");
});
test("only-legal facts require an actual one-move legal set",()=>{
  const p=Position.fromStrictFen("7k/4Q3/5K2/8/8/8/8/8 w - - 0 1"),path=["e7f8","h8h7"];
  const evidence=buildEvidencePacket(p,analysis(p.fen(),path)),plan=buildCoachingPlan(evidence,{fen:p.fen(),level:"intermediate",type:"why_best"});
  const only=plan.facts.find(f=>f.kind==="only_legal")!;expect(only).toBeDefined();expect(Position.fromStrictFen(String(only.data.fenBefore)).legalMoves()).toHaveLength(1);
  expect(buildCoachingPlan(packet,req()).facts.some(f=>f.kind==="only_legal")).toBe(false);
});
test("a parried probe must be stopped by the actual played board",()=>{
  const probeFen=fen.replace(" w "," b "),p=Position.fromStrictFen(probeFen),move=p.legalMoves().find(m=>m.uci==="d5d1")!;
  const evidence=buildEvidencePacket(root,analysis(fen,["d1d5"],90),"d1d5",undefined,undefined,analysis(root.play("d1d5").fen(),["e8e7"],90));
  evidence.threats.threatBefore={kind:"before",real:true,fen:probeFen,threatMove:move,pvUci:[move.uci],pvSan:[move.san]};
  const r={fen,move:"d1d5",type:"why_good" as const,level:"intermediate" as const},plan=buildCoachingPlan(evidence,r);
  expect(plan.facts.find(f=>f.kind==="threat_parried")?.data.replyLegal).toBe(false);
  evidence.threats.threatBefore.real=false;expect(buildCoachingPlan(evidence,r).facts.some(f=>f.kind==="threat_parried")).toBe(false);
});
