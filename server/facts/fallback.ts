import type {CoachingFact,CoachingPart,CoachingPlan}from"../../shared/coaching";
import type {EvidencePacket,ExplainRequest}from"../../shared/types";
import {Position}from"../chess/position";
import {replay}from"./coach-plan";
import {forSide}from"../../shared/winprob";
/** No concept/tactic/structure detectors: only legal replay and supplied engine scores. */
export function fallbackPlan(packet:EvidencePacket,request:ExplainRequest):CoachingPlan{
 const root=Position.fromStrictFen(packet.position.fen),facts:CoachingFact[]=[];
 const add=(kind:string,parts:CoachingPart[])=>facts.push({id:`fallback.${kind}`,kind,section:"opening",priority:100,required:true,data:{},variants:[parts]});
 const t=(text:string):CoachingPart=>({text}),played=packet.playedMove,best=packet.lines.find(l=>l.rank===1)??packet.lines[0];
 const playedSteps=played?replay(root,[played.move.uci,...played.facts.refutation?.pvUci??[]],3,"played"):[];
 if(playedSteps[0])add("played",[t("You played "),playedSteps[0].part,t(".")]);
 if(played&&Number.isFinite(played.winBefore)&&Number.isFinite(played.winAfter))add("evaluation",[t(`The engine's expected score changes from ${played.winBefore.toFixed(1)}% to ${played.winAfter.toFixed(1)}%.`)]);
 const replies=playedSteps.slice(1);if(replies.length)add("reply",[t("The reply line is "),...replies.flatMap((s,i)=>[...(i?[t(" ")]:[]),s.part]),t(".")]);
 const steps=best?replay(root,best.pvUci,3,"better"):[];
 if(steps[0]){
  add("best",[t(played&&played.move.uci!==steps[0].move.uci?"Instead, the engine prefers ":"The engine's first choice is "),steps[0].part,t(".")]);
  const score=best&&forSide(best.score,root.turn).winPct;
  if(typeof score==="number"&&Number.isFinite(score))add("why",[t(`Its supplied line has ${score.toFixed(1)}% expected score for the side to move.`)]);
  add("line",[t("The main line is "),...steps.flatMap((s,i)=>[...(i?[t(" ")]:[]),s.part]),t(".")]);
 }else add("missing",[t(root.status().checkmate?"This position is checkmate.":root.status().stalemate?"This position is stalemate.":"No legal engine continuation was supplied. Request analysis again to get a main line.")]);
 return{fen:root.fen(),level:request.level,horizon:3,facts};
}
