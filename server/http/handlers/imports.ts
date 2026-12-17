import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { chesscomImportRequestSchema, lichessImportRequestSchema, pgnImportRequestSchema } from "../../../shared/schemas";
import type { GameSummary } from "../../../shared/types";
import { dedupeKey, parsePgnText } from "../../chess/pgn";
import { gamesRepository } from "../../db/repos/games";
import { fetchLichessGame, fetchLichessGames, detectSide, lichessGameId } from "../../importers/lichess";
import { fetchChesscomMonth } from "../../importers/chesscom";
import { readJson } from "../middleware";

export function requireDatabase(db: Database | null): Database {
  if (!db) throw new AppError("internal", "Database unavailable; check DB_PATH and run bun run doctor");
  return db;
}
export function summary(game: ReturnType<ReturnType<typeof gamesRepository>["get"]>): GameSummary {
  const { headers, plies, initialFen, ...result } = game; return result;
}
export async function importGames(req: Request, db: Database | null, source: "pgn" | "lichess" | "chesscom") {
  const repository = gamesRepository(requireDatabase(db));
  if (source === "pgn") {
    const input = await readJson(req, pgnImportRequestSchema), parsed = parsePgnText(input.pgn);
    return Response.json(db!.transaction(() => parsed.map(game => summary(repository.save(game, source, dedupeKey(game), input.side))))());
  }
  if (source === "lichess") {
    const input = await readJson(req, lichessImportRequestSchema);
    const games = input.game ? [await fetchLichessGame(input.game, { signal: req.signal })] : (await fetchLichessGames(input.username!, { ...input, signal: req.signal })).games;
    return Response.json(db!.transaction(() => games.map(game => summary(repository.save(game, source, lichessSourceId(game.headers.Site, dedupeKey(game)), input.side ?? (input.username ? detectSide(game, input.username) : undefined)))))());
  }
  const input = await readJson(req, chesscomImportRequestSchema);
  const entries = await fetchChesscomMonth(input.username, input.year, input.month, { signal: req.signal });
  return Response.json(db!.transaction(() => entries.map(entry => summary(repository.save(entry.game, source, entry.sourceId, input.side ?? entry.side))))());
}

function lichessSourceId(site: string | undefined, fallback: string): string {
  if (site) { try { return lichessGameId(site); } catch {} }
  return fallback;
}
