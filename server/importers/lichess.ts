import { AppError } from "../../shared/errors";
import { lichessImportRequestSchema } from "../../shared/schemas";
import type { Color, ParsedGame } from "../../shared/types";
import { parsePgnText } from "../chess/pgn";
import { upstreamText, type Fetcher } from "./http";

let queue: Promise<unknown> = Promise.resolve();
async function serial<T>(work: () => Promise<T>): Promise<T> {
  const next = queue.then(work); queue = next.catch(() => {}); return next;
}
export function detectSide(game: ParsedGame, username: string): Color | undefined {
  return game.white.toLowerCase() === username.toLowerCase() ? "w" : game.black.toLowerCase() === username.toLowerCase() ? "b" : undefined;
}
export function lichessGameId(input: string): string {
  if (/^[a-zA-Z0-9]{8}$/.test(input)) return input;
  try {
    const url = new URL(input);
    if (url.protocol === "https:" && url.hostname === "lichess.org" && /^\/[a-zA-Z0-9]{8}(?:\/(?:white|black))?\/?$/.test(url.pathname)) return url.pathname.split("/")[1]!;
  } catch {}
  throw new AppError("bad_request", "Use a Lichess game URL or an 8-character id");
}
export async function fetchLichessGames(username: string, options: { max?: number | undefined; since?: number | undefined; side?: Color | undefined; signal?: AbortSignal; fetcher?: Fetcher } = {}) {
  const input = lichessImportRequestSchema.parse({ username, ...(options.max !== undefined ? { max: options.max } : {}), ...(options.since !== undefined ? { since: options.since } : {}) });
  const query = new URLSearchParams({ max: String(input.max ?? 10) });
  if (input.since !== undefined) query.set("since", String(input.since));
  if (options.side) query.set("color", options.side === "w" ? "white" : "black");
  return serial(async () => {
    const pgn = await upstreamText(`https://lichess.org/api/games/user/${encodeURIComponent(username)}?${query}`, "application/x-chess-pgn", options.fetcher, options.signal);
    return { pgn, games: pgn.trim() ? parsePgnText(pgn) : [] };
  });
}
export async function fetchLichessGame(idOrUrl: string, options: { signal?: AbortSignal; fetcher?: Fetcher } = {}) {
  const id = lichessGameId(idOrUrl);
  return serial(async () => {
    const pgn = await upstreamText(`https://lichess.org/game/export/${id}`, "application/x-chess-pgn", options.fetcher, options.signal);
    const games = parsePgnText(pgn);
    if (games.length !== 1) throw new AppError("upstream_error", "Expected one Lichess game");
    return games[0]!;
  });
}
