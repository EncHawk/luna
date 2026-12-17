import type { Level } from "../../shared/types";
import type { Database } from "bun:sqlite";
import type { ReviewJobs } from "../review/job";
import type { Narrator } from "../narrator/explain";
import { gamesRepository } from "../db/repos/games";
import { importGames, requireDatabase } from "./handlers/imports";
import { listGames, oneGame } from "./handlers/games";
import { explainReview, requireJobs, reviewEvents, startReview } from "./handlers/review";

export function gameRoutes(db: Database | null, jobs: ReviewJobs | null | undefined, route: (methods: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>, narrator?: Narrator, reviewDepth?: () => number, defaultLevel?: () => Level) {
  const id = (req: Request) => decodeURIComponent(new URL(req.url).pathname.split("/")[3]!);
  return {
    "/api/import/pgn": route("POST", req => importGames(req, db, "pgn")),
    "/api/import/lichess": route("POST", req => importGames(req, db, "lichess")),
    "/api/import/chesscom": route("POST", req => importGames(req, db, "chesscom")),
    "/api/games": route("GET", req => listGames(req, db)),
    "/api/games/:id": route("GET, DELETE", async req => {
      if (req.method === "GET") return oneGame(db, id(req));
      // Drain active work before the foreign-key cascade removes its rows.
      const repository = gamesRepository(requireDatabase(db)); repository.get(id(req));
      const reviews = db!.query<{ id: string }, [string]>("SELECT id FROM reviews WHERE game_id=?").all(id(req));
      for (const review of reviews) await requireJobs(jobs).cancel(review.id);
      repository.remove(id(req)); return Response.json({ ok: true });
    }),
    "/api/reviews": route("POST", req => startReview(req, db, jobs, reviewDepth?.())),
    "/api/reviews/:id": route("GET", req => Response.json(requireJobs(jobs).storage.get(id(req)))),
    "/api/reviews/:id/events": route("GET", req => reviewEvents(req, id(req), jobs)),
    "/api/reviews/:id/cancel": route("POST", async req => { await requireJobs(jobs).cancel(id(req)); return Response.json({ ok: true }); }),
    "/api/reviews/:id/explain": route("POST", req => explainReview(req, id(req), jobs, narrator, defaultLevel?.())),
  };
}
