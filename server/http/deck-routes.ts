import type { Database } from "bun:sqlite";
import type { ReviewJobs } from "../review/job";
import type { Analyzer } from "../engine/analyze";
import { deckStats, dueCards, fromReview, grade } from "./handlers/deck";

export function deckRoutes(db: Database | null, jobs: ReviewJobs | null | undefined, analyzer: Analyzer, route: (methods: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>) {
  return {
    "/api/deck/from-review": route("POST", req => fromReview(req, db, jobs, analyzer)),
    "/api/deck/due": route("GET", req => dueCards(req, db)),
    "/api/deck/stats": route("GET", () => deckStats(db)),
    "/api/deck/:id/grade": route("POST", req => grade(req, db, decodeURIComponent(new URL(req.url).pathname.split("/")[3]!))),
  };
}
