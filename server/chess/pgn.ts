import { createHash } from "node:crypto";
import { parsePgn, startingPosition } from "chessops/pgn";
import { makeSan, parseSan } from "chessops/san";
import { AppError } from "../../shared/errors";
import { START_FEN } from "../../shared/constants";
import type { GamePly, ParsedGame } from "../../shared/types";
import { Position } from "./position";

const invalid = (game: number, ply: number, token: string, reason?: string): never => { throw new AppError("invalid_pgn", `Game ${game}, ply ${ply}: ${token}`, { game, ply, token, ...(reason ? { reason } : {}) }); };

export function replayGame(game: ReturnType<typeof parsePgn>[number], index = 1): { initialFen: string; plies: GamePly[] } {
  if (game.headers.has("Variant") && game.headers.get("Variant")!.toLowerCase() !== "standard") invalid(index, 0, game.headers.get("Variant")!, "unsupported_variant");
  if (game.headers.has("FEN") && game.headers.get("SetUp") !== "1") invalid(index, 0, "FEN requires SetUp 1");
  let position: Position;
  try { position = Position.fromStrictFen(game.headers.get("FEN") ?? START_FEN); }
  catch { return invalid(index, 0, game.headers.get("FEN") ?? "start", "invalid_start"); }
  const initialFen = position.fen(), native = startingPosition(game.headers).unwrap(), plies: GamePly[] = [];
  for (const node of game.moves.mainline()) {
    const parsed = parseSan(native, node.san);
    if (!parsed) invalid(index, plies.length + 1, node.san);
    const san = makeSan(native, parsed!), move = position.legalMoves().find(m => m.san === san);
    if (!move) invalid(index, plies.length + 1, node.san);
    const after = position.play(move!.uci);
    plies.push({ ply: plies.length + 1, uci: move!.uci, san: move!.san, fenBefore: position.fen(), fenAfter: after.fen() });
    native.play(parsed!); position = after;
  }
  return { initialFen, plies };
}

// chessops deliberately skips unknown tokens. Keep a lexical guard so malformed moves cannot disappear.
export function parsePgnText(text: string): ParsedGame[] {
  if (new TextEncoder().encode(text).length > 1024 * 1024) throw new AppError("payload_too_large", "PGN exceeds 1 MB");
  const games: ParsedGame[] = [];
  let headers: string[] = [], tokens: string[] = [], variations = 0, nesting = 0, ended = false;
  const finish = () => {
    if (!headers.length && !tokens.length) return;
    if (games.length >= 50) invalid(51, 0, "More than 50 games");
    const pgn = headers.join("\n") + "\n\n" + tokens.join(" ");
    const game = parsePgn(pgn)[0];
    if (!game) invalid(games.length + 1, 0, "Empty game");
    const warnings: string[] = [];
    // Verify the parser consumed each complete SAN token rather than a substring of it.
    const moves = tokens.filter(t => !/^(1-0|0-1|1\/2-1\/2|\*)$/.test(t));

    for (const [i, token] of moves.entries()) {
      const one = parsePgn(token)[0];
      if (!one || [...one.moves.mainline()].length !== 1 || [...one.moves.mainline()][0]!.san !== token.replace(/[0o]/g, "O")) invalid(games.length + 1, i + 1, token);
    }
    const replay = replayGame(game!, games.length + 1);
    if (variations) warnings.push(`Skipped ${variations} variation(s)`);
    if (!ended || nesting) warnings.push(`stopped at ply ${replay.plies.length}`);
    games.push({ ...replay, headers: Object.fromEntries(game!.headers), white: game!.headers.get("White") ?? "?", black: game!.headers.get("Black") ?? "?", result: game!.headers.get("Result") ?? "*", warnings, pgn });
    headers = []; tokens = []; variations = 0; nesting = 0; ended = false;
  };
  const lexer = /\s+|%[^\n]*|;[^\n]*|\{[^}]*\}?|\[[A-Za-z0-9_+#=:-]+\s+"(?:[^"\\]|\\.)*"\]|\(|\)|\$\d+|\d+\.(?:\.\.)?|[^\s(){};]+/gy;
  let offset = 0;
  while (offset < text.length) {
    lexer.lastIndex = offset;
    const match = lexer.exec(text);
    if (!match) invalid(games.length + 1, tokens.length + 1, text.slice(offset, offset + 30));
    offset = lexer.lastIndex;
    let token = match![0];
    if (/^\s|^[%;{]/.test(token)) continue;
    if (token.startsWith("[")) { if (tokens.length) finish(); headers.push(token); continue; }
    if (token === "(") { nesting++; variations++; continue; }
    if (token === ")") { if (!nesting) invalid(games.length + 1, tokens.length + 1, token); nesting--; continue; }
    if (nesting || /^\$|^\d+\.|^[!?]+$/.test(token)) continue;
    if (ended) finish();
    token = token.replace(/(?:\$\d+)+$/, "").replace(/[!?]+$/, "");
    tokens.push(token);
    if (/^(1-0|0-1|1\/2-1\/2|\*)$/.test(token)) ended = true;
  }
  finish();
  if (!games.length) invalid(1, 0, "No games found");
  return games;
}
export function dedupeKey(game: ParsedGame): string {
  return createHash("sha1").update(JSON.stringify([game.initialFen, game.plies.map(p => p.uci), game.white, game.black, game.headers.Date ?? ""])).digest("hex");
}
