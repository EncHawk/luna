import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { cardGradeSchema, deckDueQuerySchema, deckFromReviewSchema } from "../../../shared/schemas";
import type { ReviewJobs } from "../../review/job";
import type { Analyzer } from "../../engine/analyze";
import { cardsRepository } from "../../db/repos/cards";
import { prepareReviewCards, gradeCard } from "../../training/deck";
import { readJson } from "../middleware";
import { requireDatabase } from "./imports";
import { requireJobs } from "./review";

export async function fromReview(req: Request, database: Database | null, jobs: ReviewJobs | null | undefined, analyzer: Analyzer) {
  const input = await readJson(req, deckFromReviewSchema), db = requireDatabase(database);
  const review = requireJobs(jobs).storage.get(input.reviewId);
  const cards = await prepareReviewCards(review, input.side ?? review.side, analyzer, req.signal);
  return Response.json(cardsRepository(db).add(cards));
}
export function dueCards(req: Request, db: Database | null) {
  const query = deckDueQuerySchema.safeParse(Object.fromEntries(new URL(req.url).searchParams));
  if (!query.success) throw new AppError("bad_request", "Invalid due-card query");
  return Response.json(cardsRepository(requireDatabase(db)).due(query.data.limit));
}
export async function grade(req: Request, db: Database | null, id: string) {
  const input = await readJson(req, cardGradeSchema);
  return Response.json(cardsRepository(requireDatabase(db)).grade(id, input, gradeCard));
}
export function deckStats(db: Database | null) { return Response.json(cardsRepository(requireDatabase(db)).stats()); }
