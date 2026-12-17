import type { Fact, Probes } from "../../shared/types";
import { Position } from "../chess/position";
import { fact } from "./common";

export function threatFacts(probes?: Probes): Fact[] {
  if (!probes) return [];
  return [probes.threatBefore, probes.threatAfter].flatMap(probe => {
    if (!probe.real || !probe.fen || !probe.threatMove?.flags.includes("mate")) return [];
    const move = probe.threatMove;
    return [fact({ type: "mate_threat", side: Position.fromStrictFen(probe.fen).turn, squares: [move.from, move.to], pieces: [], salience: 100,
      data: { move, mateIn: 1, source: probe.kind }, text: `${move.san} is a mate-in-one threat after passing the turn.` })];
  });
}
