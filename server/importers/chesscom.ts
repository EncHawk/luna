import { z } from "zod";
import { AppError } from "../../shared/errors";
import { chesscomImportRequestSchema } from "../../shared/schemas";
import { parsePgnText } from "../chess/pgn";
import { upstreamText, type Fetcher } from "./http";
import { detectSide } from "./lichess";

const archiveSchema = z.object({ games: z.array(z.object({ url: z.string().url(), pgn: z.string(), white: z.object({ username: z.string() }), black: z.object({ username: z.string() }) })) });
export async function fetchChesscomMonth(username: string, year: number, month: number, options: { signal?: AbortSignal; fetcher?: Fetcher } = {}) {
  chesscomImportRequestSchema.parse({ username, year, month });
  const text = await upstreamText(`https://api.chess.com/pub/player/${encodeURIComponent(username)}/games/${year}/${String(month).padStart(2, "0")}`, "application/json", options.fetcher, options.signal);
  let archive: z.infer<typeof archiveSchema>;
  try { archive = archiveSchema.parse(JSON.parse(text)); }
  catch { throw new AppError("upstream_error", "Invalid chess.com archive response"); }
  if (archive.games.length > 50) throw new AppError("upstream_error", "Archive exceeds the 50-game import limit; download and split its PGN");
  return archive.games.map(entry => {
    const games = parsePgnText(entry.pgn);
    if (games.length !== 1) throw new AppError("upstream_error", "Expected one PGN per chess.com game");
    return { game: games[0]!, sourceId: entry.url, side: detectSide({ ...games[0]!, white: entry.white.username, black: entry.black.username }, username) };
  });
}
