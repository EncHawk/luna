import type { Database } from "bun:sqlite";
import type { Color, Game, GameSummary, ParsedGame } from "../../../shared/types";
import { AppError } from "../../../shared/errors";

export function gamesRepository(db: Database) {
  const get = (id: string): Game => {
    const row = db.query<{ game_json: string }, [string]>("SELECT game_json FROM games WHERE id=?").get(id);
    if (!row) throw new AppError("not_found", "Game not found");
    return JSON.parse(row.game_json);
  };
  return {
    get,
    list(limit = 50, offset = 0): GameSummary[] {
      return db.query<{ game_json: string }, [number, number]>("SELECT game_json FROM games ORDER BY imported_at DESC, id LIMIT ? OFFSET ?").all(limit, offset).map(row => {
        const { plies, headers, initialFen, ...summary } = JSON.parse(row.game_json) as Game; return summary;
      });
    },
    save(parsed: ParsedGame, source: Game["source"], sourceId: string, side?: Color): Game {
      const existing = db.query<{ id: string }, [string, string]>("SELECT id FROM games WHERE source=? AND source_id=?").get(source, sourceId);
      if (existing) return get(existing.id);
      const rating = (value?: string) => value && /^\d+$/.test(value) && Number.isSafeInteger(Number(value)) ? Number(value) : undefined;
      const whiteElo = rating(parsed.headers.WhiteElo), blackElo = rating(parsed.headers.BlackElo), playedAt = parsed.headers.UTCDate ?? parsed.headers.Date;
      const { pgn, ...data } = parsed;
      const game: Game = { ...data, id: crypto.randomUUID(), source, plyCount: parsed.plies.length,
        ...(side ? { side } : {}), ...(whiteElo !== undefined ? { whiteElo } : {}), ...(blackElo !== undefined ? { blackElo } : {}), ...(playedAt ? { playedAt } : {}) };
      db.query("INSERT INTO games VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)").run(game.id, source, sourceId, game.white, game.black, game.result, whiteElo ?? null, blackElo ?? null, playedAt ?? null, side ?? null, pgn, Date.now(), JSON.stringify(game));
      return game;
    },
    remove(id: string) { get(id); db.query("DELETE FROM games WHERE id=?").run(id); },
  };
}
export type GamesRepository = ReturnType<typeof gamesRepository>;
