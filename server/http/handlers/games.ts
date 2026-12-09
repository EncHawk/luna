import { z } from "zod";
import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { gamesRepository } from "../../db/repos/games";
import { requireDatabase } from "./imports";
const pagination = z.object({ limit: z.coerce.number().int().min(1).max(100).default(50), offset: z.coerce.number().int().nonnegative().safe().default(0) });
export function listGames(req: Request, db: Database | null) {
  const input = pagination.safeParse(Object.fromEntries(new URL(req.url).searchParams));
  if (!input.success) throw new AppError("bad_request", "Invalid pagination");
  return Response.json(gamesRepository(requireDatabase(db)).list(input.data.limit, input.data.offset));
}
export function oneGame(db: Database | null, id: string) { return Response.json(gamesRepository(requireDatabase(db)).get(id)); }
