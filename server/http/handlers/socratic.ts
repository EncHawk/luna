import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { socraticExplainSchema, socraticGuessSchema, socraticHintRequestSchema, socraticStartSchema } from "../../../shared/schemas";
import type { Level, SocraticStart } from "../../../shared/types";
import { cardsRepository } from "../../db/repos/cards";
import type { Narrator } from "../../narrator/explain";
import type { ReviewJobs } from "../../review/job";
import type { SocraticRounds } from "../../training/socratic";
import { readJson } from "../middleware";
import { narrate } from "./explain";
import { requireDatabase } from "./imports";
import { requireJobs } from "./review";

export function sourceFen(input: SocraticStart, db: Database | null, jobs?: ReviewJobs | null) {
  if (input.source === "board") return input.fen;
  if (input.source === "review") {
    const review = requireJobs(jobs).storage.get(input.reviewId);
    const mistakes = review.plies.filter(p => ["mistake", "blunder"].includes(p.classification));
    const ply = input.ply ? mistakes.find(p => p.ply === input.ply) : mistakes.sort((a, b) => b.loss - a.loss || a.ply - b.ply)[0];
    if (!ply) throw new AppError("bad_request", "Choose a reviewed mistake or blunder");
    return ply.fenBefore;
  }
  const due = cardsRepository(requireDatabase(db)).due(100);
  const card = input.cardId ? due.find(c => c.id === input.cardId) : due[0];
  if (!card) throw new AppError("not_found", "No eligible due card was found");
  return card.fen;
}
export async function startSocratic(req: Request, rounds: SocraticRounds, db: Database | null, jobs?: ReviewJobs | null) {
  const input = await readJson(req, socraticStartSchema);
  req.signal.throwIfAborted();
  return Response.json(rounds.startSocratic(sourceFen(input, db, jobs)));
}
export async function hint(req: Request, rounds: SocraticRounds, defaultLevel: Level = "intermediate") {
  const { handleId, explanationLevel } = await readJson(req, socraticHintRequestSchema);
  return Response.json(await rounds.nextHint(handleId, req.signal, explanationLevel ?? defaultLevel));
}
export async function guess(req: Request, rounds: SocraticRounds) {
  const { handleId, move } = await readJson(req, socraticGuessSchema);
  return Response.json(await rounds.scoreGuess(handleId, move, req.signal));
}
export async function explainSocratic(req: Request, rounds: SocraticRounds, narrator?: Narrator, defaultLevel: Level = "intermediate") {
  const input = await readJson(req, socraticExplainSchema.extend({ level: socraticExplainSchema.shape.level.default(defaultLevel) }));
  if (!narrator) throw new AppError("internal", "Narrator unavailable");
  const reveal = rounds.reveal(input.handleId, input.level);
  return narrate(req, narrator, reveal.request, async signal => { signal.throwIfAborted(); return reveal.packet; });
}
