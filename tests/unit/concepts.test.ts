import {expect,test} from "bun:test";
import {Position} from "../../server/chess/position";
import {conceptDeltas,conceptPhrase,conceptsAt,type ConceptKind} from "../../server/facts/concepts";
import {buildEvidencePacket} from "../../server/facts";
import {buildCoachingPlan} from "../../server/facts/coach-plan";
import {renderCoachingPlan,codeSelection} from "../../server/narrator/render";
import type {AnalysisResult} from "../../shared/types";
const cases:[ConceptKind,string,string,("gains"|"loses"|"keeps")?][]=[
 ["open_file","6k1/8/8/8/8/8/P7/R5K1 w - - 0 1","a1d1"],
 ["semi_open_file","6k1/8/3p4/8/8/8/P7/R5K1 w - - 0 1","a1d1"],
 ["seventh_rank","3r2k1/8/8/8/8/8/8/6K1 b - - 0 1","d8d2"],
 ["seventh_rank","6k1/8/8/8/8/8/8/3R2K1 w - - 0 1","d1d7"],
 ["doubled_rooks","6k1/8/8/8/8/8/P2R4/R5K1 w - - 0 1","a1d1"],
 ["qr_battery","6k1/8/8/8/8/8/P2R4/Q5K1 w - - 0 1","a1d1"],
 ["connected_rooks","6k1/8/8/8/8/8/6KR/R7 w - - 0 1","h2h1"],
 ["fianchetto","4k3/8/8/8/8/1P6/8/2B1K3 w - - 0 1","c1b2"],
 ["fianchetto","4k3/8/8/8/8/6P1/8/4KB2 w - - 0 1","f1g2"],
 ["fianchetto","2b1k3/8/1p6/8/8/8/8/4K3 b - - 0 1","c8b7"],
 ["fianchetto","4kb2/8/6p1/8/8/8/8/4K3 b - - 0 1","f8g7"],
 ["long_diagonal_open","4k3/8/8/8/8/1P6/8/2B1K3 w - - 0 1","c1b2"],
 ["long_diagonal_blocked","4k3/8/8/8/3p4/1P6/8/2B1K3 w - - 0 1","c1b2"],
 ["qb_battery","4k3/8/8/8/8/8/1B6/3Q2K1 w - - 0 1","d1d4"],
 ["bishop_pair","5rk1/8/8/8/8/8/8/2B1KB2 b - - 0 1","f8f1","loses"],
 ["outpost","4k3/8/8/8/8/2NP4/8/4K3 w - - 0 1","c3e4"],
 ["outpost","4k3/8/8/8/8/4P1B1/8/4K3 w - - 0 1","g3f4"],
 ["centralisation","4k3/8/8/8/8/8/8/1N2K3 w - - 0 1","b1c3"],
 ["central_control","4k3/8/8/8/8/8/8/4K1N1 w - - 0 1","g1f3"],
 ["hole","4k3/8/8/8/5P2/8/3P4/4K3 w - - 0 1","d2d4"],
 ["development","4k3/8/8/8/8/8/8/4K1N1 w - - 0 1","g1f3"],
 ["castle_kingside","4k3/8/8/8/8/8/8/4K2R w K - 0 1","e1g1"],
 ["castle_queenside","4k3/8/8/8/8/8/8/R3K3 w Q - 0 1","e1c1"],
 ["pawn_shield","4k3/8/8/8/8/8/5PPP/6K1 w - - 0 1","g2g3"],
 ["king_file","4k3/8/8/8/8/7p/6P1/6K1 w - - 0 1","g2h3"],
 ["king_centre","qr2k3/8/8/8/8/8/8/Q3K2R w K - 0 1","h1h2"],
 ["luft","4k3/8/8/8/8/8/5PPP/6K1 w - - 0 1","h2h3"],
 ["passed_pawn","6k1/8/4p3/3P4/8/8/8/6K1 w - - 0 1","d5e6"],
 ["isolated_pawn","6k1/8/8/4p3/3P4/2P5/8/6K1 w - - 0 1","d4e5"],
 ["doubled_pawns","6k1/8/8/8/8/4p3/4PP2/6K1 w - - 0 1","f2e3"],
 ["backward_pawn","6k1/8/8/3P4/3p4/8/4PP2/6K1 w - - 0 1","f2f4"],
 ["pawn_chain","6k1/8/8/4P3/8/3P4/8/6K1 w - - 0 1","d3d4"],
 ["pawn_majority","6k1/p7/8/2p5/3P4/8/PP6/6K1 w - - 0 1","d4c5"],
 ["pawn_break","6k1/8/8/3p4/8/8/4P3/6K1 w - - 0 1","e2e4"],
 ["open_centre","6k1/8/8/3p4/4P3/8/8/6K1 w - - 0 1","e4d5"],
 ["closed_centre","6k1/8/3p4/8/3P4/8/8/6K1 w - - 0 1","d4d5"],
 ["pin","8/8/5k2/8/3n4/8/8/2B1K3 w - - 0 1","c1b2"],
 ["skewer","6k1/8/8/8/3q1r2/8/8/R6K w - - 0 1","a1a4"],
 ["fork","4k3/1q3r2/8/8/2N5/8/8/4K3 w - - 0 1","c4d6"],
 ["discovered_attack","4q1k1/8/8/8/8/8/4B3/4R1K1 w - - 0 1","e2f3"],
 ["hanging_piece","3r2k1/8/8/8/8/2N5/8/6K1 w - - 0 1","c3d5"],
 ["overloaded_defender","5rk1/8/8/8/5R2/r1N5/8/3Q2K1 w - - 0 1","d1d4"],
 ["back_rank_mate","6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1","a1a8"],
 ["mating_threat","6k1/5ppp/8/8/8/8/P7/R5K1 w - - 0 1","a1b1"],
];
for(const[kind,fen,uci,change="gains"]of cases)test(`${kind} delta ${uci} ${fen}`,()=>{
 const p=Position.fromStrictFen(fen),m=p.legalMoves().find(m=>m.uci===uci);expect(m).toBeDefined();const delta=conceptDeltas(p,m!);
 const found=delta.find(c=>c.kind===kind&&c.change===change);expect(found).toBeDefined();
 for(const level of ["beginner","intermediate","advanced"] as const)expect(conceptPhrase(found!,level,p.turn).length).toBeGreaterThan(5);
 expect(conceptDeltas(p,m!)).toEqual(delta);
});
test("unchanged open files and bishop setups do not become new gains on a king move",()=>{
 const p=Position.fromStrictFen("4k3/8/8/8/8/1P6/1B6/3RK3 w - - 0 1"),m=p.legalMoves().find(m=>m.uci==="e1f1")!;
 const delta=conceptDeltas(p,m);expect(delta.some(c=>c.change==="gains"&&["open_file","fianchetto","open_centre"].includes(c.kind))).toBe(false);
});
test("opening a file for a stationary rook never says the rook moved",()=>{
 const p=Position.fromStrictFen("6k1/8/8/3p4/4P3/8/8/4R1K1 w - - 0 1"),m=p.legalMoves().find(m=>m.uci==="e4d5")!,c=conceptDeltas(p,m).find(c=>c.kind==="open_file"&&c.side==="w")!;
 expect(conceptPhrase(c,"intermediate","w")).toBe("opens the e-file for your rook");
});
test("concept-led introduction, level gloss and exact move refs share code salience",()=>{
 for(const[kind,fen,uci]of cases.filter(c=>c[0]==="fianchetto"||c[0]==="open_file").slice(0,3)){
  const p=Position.fromStrictFen(fen),m=p.legalMoves().find(m=>m.uci===uci)!,score={cp:0,mate:null,winPct:50};const a:AnalysisResult={fen,depth:18,multipv:1,engine:"fixture",terminal:null,winner:null,score,evidence:null,lines:[{rank:1,move:m,score,depth:18,pvUci:[uci],pvSan:[m.san]}]};const packet=buildEvidencePacket(p,a);
  for(const level of ["beginner","intermediate","advanced"] as const){const plan=buildCoachingPlan(packet,{fen,type:"why_best",level}),out=renderCoachingPlan(plan);expect(out.text).toContain(kind==="fianchetto"?"fianchettos":"open d-file");expect(out.moveRefs[0]!.line).toEqual([uci]);expect(out.text.slice(out.moveRefs[0]!.start,out.moveRefs[0]!.end)).toBe(m.san);expect(plan.facts[0]!.data.conceptKind).toBe(kind);expect(codeSelection(plan)).toEqual(codeSelection(plan));}
 }
});
test("extension detectors plug into the same before/after delta interface",()=>{
 const p=Position.fromStrictFen("4k3/8/8/8/8/8/4P3/4K3 w - - 0 1"),m=p.legalMoves().find(m=>m.uci==="e2e4")!;
 const extra=(q:Position)=>q.pieces().some(p=>p.square==="e4"&&p.type==="p")?[{key:"prep:test",kind:"prep_test",side:"w" as const,weight:70,squares:["e4" as const],data:{}}]:[];
 expect(conceptsAt(p,[extra]).some(c=>c.kind==="prep_test")).toBe(false);expect(conceptDeltas(p,m,[extra]).some(c=>c.kind==="prep_test"&&c.change==="gains")).toBe(true);
});
for(const kind of new Set(cases.map(c=>c[0])))test(`${kind} is absent on an unrelated bare-king move`,()=>{
 const p=Position.fromStrictFen("4k3/8/8/8/8/8/8/4K3 w - - 0 1"),m=p.legalMoves().find(m=>m.uci==="e1e2")!;expect(conceptDeltas(p,m).some(c=>c.kind===kind&&c.change==="gains")).toBe(false);
});
test("near misses do not become open-file, fianchetto or outpost concepts",()=>{
 const work:[string,string,string][]=[
 ["6k1/8/8/8/8/8/P2P4/R5K1 w - - 0 1","a1d1","open_file"],
 ["4k3/8/8/8/8/8/8/2B1K3 w - - 0 1","c1b2","fianchetto"],
 ["4k3/3p4/8/8/8/2NP4/8/4K3 w - - 0 1","c3e4","outpost"],
 ];for(const[fen,uci,kind]of work){const p=Position.fromStrictFen(fen),m=p.legalMoves().find(m=>m.uci===uci)!;expect(conceptDeltas(p,m).some(c=>c.kind===kind&&c.change==="gains"&&c.side==="w")).toBe(false);}
});
test("quiet king relocation is not a newly opened file or luft plan",()=>{
 const p=Position.fromStrictFen("4r1k1/8/8/8/8/8/4N3/4K3 w - - 0 1"),m=p.legalMoves().find(m=>m.uci==="e1f1")!,delta=conceptDeltas(p,m);
 expect(delta.some(c=>["king_file","luft"].includes(c.kind))).toBe(false);const pin=delta.find(c=>c.kind==="pin"&&c.change==="loses")!;expect(conceptPhrase(pin,"intermediate","w")).toContain("breaks the pin");
});
test("an escaping hanging queen is rescued, not described as removing a problem",()=>{
 const p=Position.fromStrictFen("4k3/8/8/3q4/8/8/3R4/4K3 b - - 0 1"),m=p.legalMoves().find(m=>m.uci==="d5c4")!,c=conceptDeltas(p,m).find(c=>c.kind==="hanging_piece"&&c.change==="loses")!;
 expect(conceptPhrase(c,"intermediate","w")).toBe("gets the opponent's queen out of a hanging-piece situation");
});
