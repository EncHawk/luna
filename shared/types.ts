// M0 wire contracts. Analysis/chess/narration types arrive with their milestones.
export type NarratorMode = "model" | "hybrid" | "template";
export type UciMove = string;
export type UciState = "starting" | "idle" | "searching" | "stopping" | "dead";
export type UciScore = { cp: number; mate?: never } | { mate: number; cp?: never };
export interface InfoRecord {
  depth: number;
  seldepth?: number;
  multipv: number;
  score: UciScore;
  bound?: "lowerbound" | "upperbound";
  wdl?: [number, number, number];
  nodes?: number;
  nps?: number;
  timeMs?: number;
  pv: UciMove[];
}
export interface BestMoveRecord {
  bestmove: UciMove | null;
  ponder?: UciMove;
}
export interface Health {
  ok: boolean;
  engine: {
    name: string | null;
    version: string | null;
    poolSize: number;
    busy: number;
    state: UciState;
    error?: string;
  };
  narrator: { mode: NarratorMode; modelFile: string; state: "not_implemented" };
  maia: { available: boolean; ratings: number[] };
  db: { ok: boolean };
}
