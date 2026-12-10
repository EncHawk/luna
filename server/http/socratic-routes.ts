import type { Level } from "../../shared/types";
import type { Database } from "bun:sqlite";
import type { Analyzer } from "../engine/analyze";
import type { Narrator } from "../narrator/explain";
import type { ReviewJobs } from "../review/job";
import { SocraticRounds } from "../training/socratic";
import { explainSocratic, guess, hint, startSocratic } from "./handlers/socratic";
export function socraticRoutes(db: Database | null, jobs: ReviewJobs | null | undefined, analyzer: Analyzer, narrator: Narrator | undefined, route: (methods: string, handler: (req: Request) => Response | Promise<Response>) => (req: Request) => Promise<Response>, defaultLevel: () => Level = () => "intermediate") {
  const rounds = new SocraticRounds(analyzer, { defaultLevel });
  return {
    "/api/socratic/start": route("POST", req => startSocratic(req, rounds, db, jobs)),
    "/api/socratic/hint": route("POST", req => hint(req, rounds, defaultLevel())),
    "/api/socratic/guess": route("POST", req => guess(req, rounds)),
    "/api/socratic/explain": route("POST", req => explainSocratic(req, rounds, narrator, defaultLevel())),
  };
}
