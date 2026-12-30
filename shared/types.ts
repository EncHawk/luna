import type { z } from "zod";
import type { colorSchema, pieceTypeSchema, squareSchema, moveSchema, positionViewSchema, positionRequestSchema, fenImportResultSchema, historyEntrySchema, moveNodeSchema, pgnTreeSchema, openingSchema, healthSchema, scoreSchema, lineSchema, analysisResultSchema, analysisProgressSchema, analyzeRequestSchema, factSchema, probeResultSchema, probesSchema, moveFactsSchema, evidencePacketSchema, evidenceRequestSchema, classificationSchema, humanLikeSchema } from "./schemas";

export type Score = z.infer<typeof scoreSchema>;
export type Line = z.infer<typeof lineSchema>;
export type AnalysisResult = z.infer<typeof analysisResultSchema>;
export type AnalysisProgress = z.infer<typeof analysisProgressSchema>;
export type AnalyzeRequest = z.infer<typeof analyzeRequestSchema>;
export type EnginePriority = 0 | 1 | 2;
export type AnalyzeOptions = Omit<AnalyzeRequest, "fen" | "facts" | "probes"> & { priority?: EnginePriority; signal?: AbortSignal; exact?: boolean; /** The board being played on: keeps Stockfish's hash between moves. */ live?: boolean; searchTimeoutMs?: number; nodeLimit?: number };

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
export type MoveNode = z.infer<typeof moveNodeSchema>;
export type PgnTree = z.infer<typeof pgnTreeSchema>;
export type OpeningResult = z.infer<typeof openingSchema>;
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

// M4 narration contracts; extra claim variants cover structure, played-move assessment and comparison.
export type Level = "beginner" | "intermediate" | "advanced";
export type QuestionType = "why_best" | "why_mistake" | "why_good" | "threat" | "compare" | "human_vs_engine" | "follow_up";
export interface ExplainRequest { fen: string; lastMove?: { fenBefore: string; uci: string }; type: QuestionType; level: Level; move?: string; moves?: [string, string]; question?: string; rating?: number; depth?: number; multipv?: number }
type ClaimParams = {
  human_move: { move: string; rating: number; prob: number };
  played_move: { move: string };
  compare_moves: { moves: [string, string] };
  best_move: { move: string }; hangs: { square: Square; color: Color };
  attacks: { from: Square; to: Square }; defends: { from: Square; to: Square };
  pins: { pinner: Square; pinned: Square; target: Square }; forks: { move: string; targets: Square[] };
  trapped: { square: Square }; gives_check: { move: string }; is_mate: { line: number; plies: number };
  wins_material: { line: number; ply: number; amount: number; side: Color };
  threatens: { move: string }; refutes: { played: string; reply: string }; eval_swing: { before: number; after: number };
  passed_pawn: { square: Square }; principle: { text: string }; position_fact: { fact: Fact };
};
export type ClaimType = keyof ClaimParams;
export type Claim = { [K in ClaimType]: { id: string; type: K; params: ClaimParams[K]; at: string; factId?: string; status: "verified" | "dropped" | "principle"; reason?: string; text: string; squares: Square[]; arrows: { from: Square; to: Square }[] } }[ClaimType];
export type MoveRef = z.infer<typeof reviewContracts.moveRefSchema>;
export interface PostCheck { ok: boolean; flagged: string[] }
export interface NarrationMetrics { selectionValid?: boolean; selectionError?: string; selectedFactIds?: string[]; scriptCopyRatio?: number; promptTokens?: number; selected: number; verified: number; attempts: number; rawFlagged: boolean; coverage: boolean; firstTokenMs: number | null; elapsedMs: number; completionTokens: number; tokensPerSecond: number | null; peakMemoryBytes: number | null; loadMs: number; healthy: boolean }
export type NarrationEvent =
  | { event: "status"; data: { state: string; message?: string } }
  | { event: "evidence"; data: { lines: number; facts: number; threats: EvidencePacket["threats"] } }
  | { event: "claims"; data: { claims: Claim[] } }
  | { event: "move_refs"; data: { moveRefs: MoveRef[] } }
  | { event: "token"; data: { text: string } }
  | { event: "postcheck"; data: PostCheck }
  | { event: "done"; data: { mode: NarratorMode; cached: boolean; text: string; moveRefs: MoveRef[]; metrics: NarrationMetrics } };

export type ReviewExplainRequest = z.infer<typeof reviewContracts.reviewExplainRequestSchema>;

// M6 Socratic contracts.
import type * as socraticContracts from "./schemas";
export type SocraticStart = z.infer<typeof socraticContracts.socraticStartSchema>;
export type SocraticRound = z.infer<typeof socraticContracts.socraticRoundSchema>;
export type SocraticHint = z.infer<typeof socraticContracts.socraticHintSchema>;
export type HintClaim = z.infer<typeof socraticContracts.hintClaimSchema>;
export type GuessResult = z.infer<typeof socraticContracts.guessResultSchema>;
export type Settings = z.infer<typeof reviewContracts.settingsSchema>;
export type ModelChoice = z.infer<typeof reviewContracts.modelChoiceSchema>;
export type SettingsUpdate = z.infer<typeof reviewContracts.settingsUpdateSchema>;

export type AvailableMemory = z.infer<typeof reviewContracts.availableMemorySchema>;
