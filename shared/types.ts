export type Color = "w" | "b";
export type PieceType = "p" | "n" | "b" | "r" | "q" | "k";
export type Square = `${"a" | "b" | "c" | "d" | "e" | "f" | "g" | "h"}${1 | 2 | 3 | 4 | 5 | 6 | 7 | 8}`;
export interface Piece { type: PieceType; color: Color }
export type MoveFlag = "capture" | "check" | "mate" | "castle" | "enPassant" | "promotion";
export interface Move {
  uci: UciMove; san: string; from: Square; to: Square;
  promotion?: PieceType; captured?: PieceType; flags: MoveFlag[];
}
export interface PositionStatus {
  check: boolean; checkmate: boolean; stalemate: boolean;
  insufficientMaterial: boolean; fiftyMove: boolean;
}
export interface Material { white: number; black: number; balance: number }
export interface HistoryEntry { uci: UciMove; san: string; fen: string }
export interface PositionView {
  fen: string; turn: Color; moveNumber: number; board: string[];
  pieces: (Piece & { sq: Square })[]; legalMoves: Move[];
  status: PositionStatus; material: Material;
  lastMove?: { uci: UciMove; san: string }; history?: HistoryEntry[];
}
export interface FenWarning { code: string; message: string }
export interface FenImportResult extends PositionView { warnings: FenWarning[] }
export interface PositionRequest { fen: string; moves?: UciMove[] }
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
