import type { z } from "zod";
import type { colorSchema, pieceTypeSchema, squareSchema, moveSchema, positionViewSchema, positionRequestSchema, fenImportResultSchema, historyEntrySchema, healthSchema, scoreSchema, lineSchema, analysisResultSchema, analysisProgressSchema, analyzeRequestSchema, factSchema, probeResultSchema, probesSchema, moveFactsSchema, evidencePacketSchema, evidenceRequestSchema, classificationSchema, humanLikeSchema } from "./schemas";

export type Score = z.infer<typeof scoreSchema>;
export type Line = z.infer<typeof lineSchema>;
export type AnalysisResult = z.infer<typeof analysisResultSchema>;
export type AnalysisProgress = z.infer<typeof analysisProgressSchema>;
export type AnalyzeRequest = z.infer<typeof analyzeRequestSchema>;
export type EnginePriority = 0 | 1 | 2;
export type AnalyzeOptions = Omit<AnalyzeRequest, "fen" | "facts" | "probes"> & { priority?: EnginePriority; signal?: AbortSignal; exact?: boolean };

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

export type Fact = z.infer<typeof factSchema>;
export type FactType = Fact["type"];
export type FactInput = Fact extends infer F ? F extends Fact ? Omit<F, "id"> : never : never;
export type ProbeResult = z.infer<typeof probeResultSchema>;
export type Probes = z.infer<typeof probesSchema>;
export type MoveFacts = z.infer<typeof moveFactsSchema>;
export type EvidencePacket = z.infer<typeof evidencePacketSchema>;
export type EvidenceRequest = z.infer<typeof evidenceRequestSchema>;
export type Classification = z.infer<typeof classificationSchema>;
export type Phase = EvidencePacket["position"]["phase"];
export type HumanLike = z.infer<typeof humanLikeSchema>;

import type * as reviewContracts from "./schemas";
export type GameSummary = z.infer<typeof reviewContracts.gameSummarySchema>;
export type Game = z.infer<typeof reviewContracts.gameSchema>;
export type GamePly = z.infer<typeof reviewContracts.gamePlySchema>;
export type Review = z.infer<typeof reviewContracts.reviewSchema>;
export type ReviewSummary = Omit<Review, "plies">;
export type ReviewPly = z.infer<typeof reviewContracts.reviewPlySchema>;
export type ReviewRequest = z.infer<typeof reviewContracts.reviewRequestSchema>;
export type ParsedGame = Pick<Game, "white" | "black" | "result" | "headers" | "plies" | "initialFen" | "warnings"> & { pgn: string };
export type ThemeTag = z.infer<typeof reviewContracts.themeTagSchema>;
export type Card = z.infer<typeof reviewContracts.cardSchema>;
export type CardSchedule = z.infer<typeof reviewContracts.cardScheduleSchema>;
export type CardGrade = z.infer<typeof reviewContracts.cardGradeSchema>;
export type CardGradeResult = z.infer<typeof reviewContracts.cardGradeResultSchema>;
export type DeckStats = z.infer<typeof reviewContracts.deckStatsSchema>;
export type DeckCardSource = Pick<Card, "fen" | "tags" | "phase"> & { bestUci: string; accepted: string[]; playedUci: string; gameId: string; ply: number };
