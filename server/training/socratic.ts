import { AppError } from "../../shared/errors";
import { SOCRATIC_SCORE_CAPS } from "../../shared/constants";
import type { AnalysisResult, EvidencePacket, GuessResult, Level, SocraticHint, SocraticRound } from "../../shared/types";
import { moveAccuracy } from "../../shared/winprob";
import { Position } from "../chess/position";
import type { Analyzer } from "../engine/analyze";
import { nullMoveProbe } from "../engine/probes";
import { buildEvidencePacket } from "../facts";
import { nextHint, socraticScore } from "./hints";

interface Round {
  position: Position; expiresAt: number; busy: boolean; hintsUsed: number; guess?: string;
  analysis?: AnalysisResult; packet?: EvidencePacket; result?: GuessResult; reveal?: EvidencePacket;
}
export class SocraticRounds {
  private rounds = new Map<string, Round>();
  constructor(private readonly analyzer: Analyzer, private readonly options: { now?: () => number; ttlMs?: number; limit?: number; defaultLevel?: () => Level } = {}) {}
  private now() { return (this.options.now ?? Date.now)(); }
  private expiry() { return this.now() + (this.options.ttlMs ?? 30 * 60000); }
  private prune() { for (const [id, r] of this.rounds) if (!r.busy && r.expiresAt <= this.now()) this.rounds.delete(id); }
  private get(id: string) {
    this.prune(); const round = this.rounds.get(id);
    if (!round) throw new AppError("not_found", "Socratic round not found or expired; start another round");
    round.expiresAt = this.expiry(); return round;
  }
  startSocratic(fen: string): SocraticRound {
    this.prune();
    if (this.rounds.size >= (this.options.limit ?? 256)) throw new AppError("bad_request", "Too many active Socratic rounds; wait for idle rounds to expire");
    const position = Position.fromStrictFen(fen);
    if (!position.legalMoves().length) throw new AppError("bad_request", "Choose a position with a legal move");
    const handleId = crypto.randomUUID();
    this.rounds.set(handleId, { position, expiresAt: this.expiry(), busy: false, hintsUsed: 0 });
    return { handleId, position: position.view(), hintsUsed: 0, scoreCap: 100 };
  }
  private async operate<T>(id: string, signal: AbortSignal, work: (round: Round) => Promise<T>): Promise<T> {
    const round = this.get(id);
    if (round.busy) throw new AppError("bad_request", "A Socratic request is already in progress for this round");
    signal.throwIfAborted(); round.busy = true;
    try { return await work(round); } finally { round.busy = false; }
  }
  private async prepare(round: Round, signal: AbortSignal) {
    if (round.analysis && round.packet) return { analysis: round.analysis, packet: round.packet };
    if (this.analyzer.pool.engines.some(e => e.options.threads !== 1)) throw new AppError("bad_request", "Socratic evidence requires ENGINE_THREADS=1");
    const analysis = await this.analyzer.analyze(round.position.fen(), { depth: 18, multipv: 5, exact: true, signal });
    const threats = { threatBefore: await nullMoveProbe(round.position.fen(), "before", { analyzer: this.analyzer, analysis, signal }), threatAfter: { kind: "after" as const, skipped: "not_requested" as const, real: false } };
    const packet = buildEvidencePacket(round.position, analysis, undefined, threats);
    signal.throwIfAborted(); round.analysis = analysis; round.packet = packet;
    return { analysis, packet };
  }
  async nextHint(id: string, signal: AbortSignal, level: Level = this.options.defaultLevel?.() ?? "intermediate"): Promise<SocraticHint> {
    return this.operate(id, signal, async round => {
      if (round.result || round.guess) throw new AppError("bad_request", "This round already has a confirmed guess");
      if (round.hintsUsed >= 3) throw new AppError("bad_request", "All three hints have been used");
      const { packet } = await this.prepare(round, signal), hint = nextHint(packet, round.hintsUsed + 1, level);
      signal.throwIfAborted(); round.hintsUsed++; return hint;
    });
  }
  async scoreGuess(id: string, uci: string, signal: AbortSignal): Promise<GuessResult> {
    return this.operate(id, signal, async round => {
      if (round.result) {
        if (round.result.move.uci !== uci) throw new AppError("bad_request", "Your confirmed guess is locked; start another round");
        return structuredClone(round.result);
      }
      const move = round.position.legalMoves().find(m => m.uci === uci);
      if (!move) throw new AppError("illegal_move", "Choose a legal move for this round");
      if (round.guess && round.guess !== uci) throw new AppError("bad_request", "Your confirmed guess is locked; retry scoring that move or start another round");
      round.guess = uci;
      const { analysis, packet } = await this.prepare(round, signal);
      const after = await this.analyzer.analyze(round.position.play(uci).fen(), { depth: 18, multipv: 5, exact: true, signal });
      const line = analysis.lines.find(l => l.move.uci === uci), best = analysis.lines[0];
      if (!best) throw new AppError("engine_unavailable", "Engine supplied no answer for this round");
      // Rank known candidates using one MultiPV search; a later search supplies the refutation.
      const scoredAfter = line ? { ...after, score: line.score } : after;
      const reveal = buildEvidencePacket(round.position, analysis, uci, packet.threats, undefined, scoredAfter);
      const played = reveal.playedMove!, accuracy = moveAccuracy(played.loss), accepted = line?.rank === 1 || played.loss <= 2;
      const result: GuessResult = { rank: line?.rank ?? null, loss: played.loss, classification: played.classification, accuracy,
        score: socraticScore(played.loss, round.hintsUsed), hintsUsed: round.hintsUsed, scoreCap: SOCRATIC_SCORE_CAPS[round.hintsUsed]!,
        accepted, move, bestMove: best.move, lines: analysis.lines,
        explainRequest: { fen: round.position.fen(), move: uci, type: accepted ? "why_best" : "why_mistake", level: this.options.defaultLevel?.() ?? "intermediate", depth: 18, multipv: 5 } };
      signal.throwIfAborted(); round.reveal = reveal; round.result = result;
      return structuredClone(result);
    });
  }
  reveal(id: string, level: Level) {
    const round = this.get(id);
    if (!round.result || !round.reveal) throw new AppError("bad_request", "Confirm a legal guess before revealing the explanation");
    const { fen, type } = round.result.explainRequest;
    return { packet: round.reveal, request: { fen, type, move: round.result.move.uci, level, depth: 18, multipv: 5 } };
  }
}
