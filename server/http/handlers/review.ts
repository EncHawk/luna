import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { reviewRequestSchema } from "../../../shared/schemas";
import { parsePgnText, dedupeKey } from "../../chess/pgn";
import { gamesRepository } from "../../db/repos/games";
import type { ReviewJobs } from "../../review/job";
import { readJson } from "../middleware";
import { sse } from "../sse";
import { requireDatabase } from "./imports";
export function requireJobs(jobs?: ReviewJobs | null): ReviewJobs {
  if (!jobs) throw new AppError("internal", "Review storage unavailable"); return jobs;
}
export async function startReview(req: Request, db: Database | null, jobs?: ReviewJobs | null) {
  const runner = requireJobs(jobs), repository = gamesRepository(requireDatabase(db)), input = await readJson(req, reviewRequestSchema);
  let game;
  if (input.pgn) {
    const parsed = parsePgnText(input.pgn);
    if (parsed.length !== 1) throw new AppError("bad_request", "Review requires exactly one game");
    game = repository.save(parsed[0]!, "pgn", dedupeKey(parsed[0]!), input.side);
  } else game = repository.get(input.gameId!);
  return Response.json({ reviewId: runner.start(game, input).id }, { status: 202 });
}
export function reviewEvents(req: Request, id: string, jobs?: ReviewJobs | null) {
  const runner = requireJobs(jobs); runner.storage.get(id);
  return sse(req, async (signal, send) => { for await (const item of runner.events(id, signal)) send(item.event, item.data); });
}
