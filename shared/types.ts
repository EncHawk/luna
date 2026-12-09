import type { z } from "zod";
import type { colorSchema, pieceTypeSchema, squareSchema, moveSchema, positionViewSchema, positionRequestSchema, fenImportResultSchema, historyEntrySchema, healthSchema } from "./schemas";

export type Color = z.infer<typeof colorSchema>;
export type PieceType = z.infer<typeof pieceTypeSchema>;
export type Square = z.infer<typeof squareSchema>;
export interface Piece { type: PieceType; color: Color }
export type Move = z.infer<typeof moveSchema>;
export type MoveFlag = Move["flags"][number];
export type PositionView = z.infer<typeof positionViewSchema>;
export type PositionStatus = PositionView["status"];
export type Material = PositionView["material"];
export type HistoryEntry = z.infer<typeof historyEntrySchema>;
export type FenImportResult = z.infer<typeof fenImportResultSchema>;
export type FenWarning = FenImportResult["warnings"][number];
export type PositionRequest = z.infer<typeof positionRequestSchema>;
export type Health = z.infer<typeof healthSchema>;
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
