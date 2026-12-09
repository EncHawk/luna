import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { cardGradeSchema, deckDueQuerySchema, deckFromReviewSchema } from "../../../shared/schemas";
import type { ReviewJobs } from "../../review/job";
import { cardsRepository } from "../../db/repos/cards";
import { cardsFromReview, gradeCard } from "../../training/deck";
import { readJson } from "../middleware";
import { requireDatabase } from "./imports";
import { requireJobs } from "./review";

export async function fromReview(req: Request, database: Database | null, jobs: ReviewJobs | null | undefined) {
  const input = await readJson(req, deckFromReviewSchema), db = requireDatabase(database);
  const review = requireJobs(jobs).storage.get(input.reviewId);
  return Response.json(cardsRepository(db).add(cardsFromReview(review, input.side ?? review.side)));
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
