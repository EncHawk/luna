import {expect,test} from "bun:test";
import {mkdtemp,rm} from "node:fs/promises";
import {join} from "node:path";
import {tmpdir} from "node:os";
import {Position} from "../../server/chess/position";
import {buildEvidencePacket} from "../../server/facts";
import {buildCoachingPlan} from "../../server/facts/coach-plan";
import {conceptsAt} from "../../server/facts/concepts";
import {verificationContext} from "../../server/facts/narration";
import {renderCode} from "../../server/narrator/render";
import {FileGapLog} from "../../server/narrator/gaps";
import {Narrator} from "../../server/narrator/explain";
import type {ModelRuntime} from "../../server/narrator/client";
import type {AnalysisResult,ExplainRequest} from "../../shared/types";
function fixture(fen="4k3/8/8/8/8/8/8/4K3 w - - 0 1",line=["e1f1","e8f8","f1g1"]) {
 const root=Position.fromStrictFen(fen);let p=root;const moves=line.map(uci=>{const m=p.legalMoves().find(m=>m.uci===uci)!;p=p.play(uci);return m;});
 const score={cp:0,mate:null,winPct:50};const a:AnalysisResult={fen,depth:18,multipv:1,engine:"fixture",terminal:null,winner:null,score,evidence:null,lines:[{rank:1,move:moves[0]!,score,depth:18,pvUci:line,pvSan:moves.map(m=>m.san)}]};
 const packet=buildEvidencePacket(root,a),request:ExplainRequest={fen,type:"why_best",level:"intermediate"};return{packet,request,context:verificationContext(packet)};
}
const runtime:ModelRuntime={state:"ready",modelHash:"unused",loadMs:0,peakMemoryBytes:0,async ensureReady(){throw Error("must not load");},async *generate(){throw Error("must not generate");},async stop(){}};
function refs(out:ReturnType<typeof renderCode>["rendered"]){for(const ref of out.moveRefs){expect(out.text.slice(ref.start,ref.end)).toBe(ref.san);const p=Position.fromStrictFen(ref.fenBefore);expect(p.legalMoves().find(m=>m.uci===ref.line[0])?.san).toBe(ref.san);}}
test("no concept gives short truthful engine fallback with legal linked line",()=>{
 const f=fixture(),out=renderCode(f.context,f.request);expect(out.fallback).toBe(true);expect(out.gaps).toContainEqual({reason:"empty_concepts"});expect(out.rendered.text).toContain("engine's first choice is Kf1");expect(out.rendered.text).toContain("50.0% expected score");expect(out.rendered.text).toContain("main line is Kf1 Kf8 Kg1");expect(out.rendered.text.split(/\s+/).length).toBeLessThan(120);refs(out.rendered);
});
test("a failed detector drops its observations and leaves independent concepts",()=>{
 const f=fixture("6k1/8/8/8/8/8/P7/R5K1 w - - 0 1",["a1d1"]),failures:string[]=[];
 const c=conceptsAt(Position.fromStrictFen(f.packet.position.fen),[()=>{throw Error("broken extension");}],name=>failures.push(name));expect(c.some(c=>c.kind==="open_centre")).toBe(true);expect(failures).toEqual(["extension_0"]);
 const out=renderCode({...f.context,coachingPlan:r=>buildCoachingPlan(f.packet,r,[()=>{throw Error("broken extension");}])},f.request);expect(out.fallback).toBe(false);expect(out.rendered.text).toContain("open d-file");expect(out.gaps.some(g=>g.detector==="extension_0")).toBe(true);refs(out.rendered);
});
test("intermittent failure cannot invent a before/after concept delta",()=>{
 const f=fixture("6k1/8/8/8/8/8/P7/R5K1 w - - 0 1",["a1d1"]);let calls=0;
 const out=buildCoachingPlan(f.packet,f.request,[()=>{if(calls++===0)throw Error("first snapshot");return[{key:"invented",kind:"fork",side:"w",weight:10000,squares:[],data:{}}];}]);
 expect(out.facts.some(f=>f.data.conceptKind==="fork")).toBe(false);expect(out.gaps?.length).toBeGreaterThan(0);
});
for(const mode of ["builder","renderer","budget","empty"] as const)test(`${mode} failure recovers without the failed rendering path`,()=>{
 const f=fixture();const out=renderCode({...f.context,coachingPlan:()=>{if(mode==="builder")throw Error("broken builder");const plan=f.context.coachingPlan(f.request);plan.facts=[{id:"bad",kind:"test",section:"opening",required:true,priority:100,data:{conceptKind:"test"},variants:mode==="renderer"?[]:[[{text:mode==="budget"?"word ".repeat(400):""}]]}];return plan;}},f.request);
 expect(out.fallback).toBe(true);expect(out.rendered.text).toContain("main line");expect(out.gaps[0]?.reason).toBe({builder:"builder_failure",renderer:"render_failure",budget:"section_budget",empty:"empty_render"}[mode]);refs(out.rendered);
});
test("gap export is local JSONL, queued, and records repeats including cache hits",async()=>{
 const dir=await mkdtemp(join(tmpdir(),"luna-gaps-"));try{
  const log=new FileGapLog(join(dir,"nested","narration-gaps.jsonl"));expect(await(await log.export()).text()).toBe("");
  const f=fixture(),n=new Narrator({NARRATOR_MODE:"model",NARRATOR_MAX_TOKENS:256,NARRATOR_TEMPERATURE:0},runtime,()=>f.context,100,log);
  for(let i=0;i<2;i++){const events=[];for await(const e of n.explain(f.packet,f.request,new AbortController().signal))events.push(e);expect(events.at(-1)?.event).toBe("done");expect(events.find(e=>e.event==="done")?.data.mode).toBe("template");}
  await Promise.all([log.record({fen:f.request.fen,move:"e1e2",level:"advanced",reason:"one\ntwo"}),log.record({fen:f.request.fen,level:"beginner",reason:"detector_failure",detector:"test"})]);
  const response=await n.exportGaps();expect(response.headers.get("Content-Disposition")).toContain("narration-gaps.jsonl");const rows=(await response.text()).trim().split("\n").map(s=>JSON.parse(s));expect(rows).toHaveLength(4);expect(rows[0]).toMatchObject({fen:f.request.fen,level:"intermediate",reason:"empty_concepts"});expect(rows[1]?.reason).toBe("empty_concepts");expect(rows[2]?.move).toBe("e1e2");expect(rows[2]?.reason).toBe("one\ntwo");expect(rows[3]?.detector).toBe("test");expect(rows[0]?.at).toBeString();
 }finally{await rm(dir,{recursive:true,force:true});}
});
test("unwritable gap log cannot break narration",async()=>{
 const dir=await mkdtemp(join(tmpdir(),"luna-gaps-"));try{const f=fixture(),log=new FileGapLog(dir),n=new Narrator({NARRATOR_MODE:"template",NARRATOR_MAX_TOKENS:256,NARRATOR_TEMPERATURE:0},runtime,()=>f.context,100,log);const events=[];for await(const e of n.explain(f.packet,f.request,new AbortController().signal))events.push(e);expect(events.at(-1)?.event).toBe("done");}finally{await rm(dir,{recursive:true,force:true});}
});

test("empty legal evidence still produces an honest nonempty panel",()=>{
 const f=fixture();f.packet.lines=[];
 const out=renderCode(verificationContext(f.packet),f.request);expect(out.fallback).toBe(true);expect(out.rendered.text).toContain("No legal engine continuation was supplied");expect(out.rendered.moveRefs).toEqual([]);
});
test("fallback preserves supplied played evaluation and names the alternative",async()=>{
 const packet=await Bun.file(new URL("../fixtures/evidence/01-start.json",import.meta.url)).json();
 const context=verificationContext(packet),request:ExplainRequest={fen:packet.position.fen,type:"why_mistake",level:"beginner"};
 const out=renderCode({...context,coachingPlan:()=>({fen:request.fen,level:request.level,horizon:3,facts:[]})},request);
 expect(out.rendered.text).toContain(`You played ${packet.playedMove.move.san}.`);expect(out.rendered.text).toContain(`${packet.playedMove.winBefore.toFixed(1)}% to ${packet.playedMove.winAfter.toFixed(1)}%`);expect(out.rendered.text).toContain("main line");refs(out.rendered);
});
