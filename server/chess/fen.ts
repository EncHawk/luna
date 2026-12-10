import { Chess, isImpossibleCheck } from "chessops/chess";
import { parseFen, makeFen, parseBoardFen } from "chessops/fen";
import { parseSquare } from "chessops/util";
import { FenError } from "../../shared/errors";
import { START_FEN } from "../../shared/constants";
import type { FenWarning } from "../../shared/types";

function cleanInput(input: string): string {
  let text = input.trim();
  // Quotes can surround the label, the FEN, or both.
  for (let i = 0; i < 2; i++) {
    if ((text.startsWith('"') && text.endsWith('"')) || (text.startsWith("'") && text.endsWith("'"))) text = text.slice(1, -1).trim();
    text = text.replace(/^FEN:\s*/i, "").trim();
  }
  if (text.toLowerCase() === "startpos") return START_FEN;
  if (/^https?:\/\//i.test(text)) {
    try {
      const url = new URL(text);
      if (url.hostname !== "lichess.org" && url.hostname !== "www.lichess.org") throw new Error();
      const path = decodeURIComponent(url.pathname).replace(/^\/analysis\/(?:standard\/)?/, "");
      if (!url.pathname.startsWith("/analysis/")) throw new Error();
      text = path.replace(/_/g, " ");
    } catch { throw new FenError("field_count", "Expected a FEN or Lichess analysis URL"); }
  }
  return text.replace(/\s+/g, " ").trim();
}

/** Internal validated chessops value; only Position exposes it to the rest of the app. */
export function readFen(input: string, loose: boolean): { chess: Chess; warnings: FenWarning[] } {
  if (!loose && /[\r\n\0]/.test(input)) throw new FenError("field_count", "Strict FEN must be one line with six fields");
  const text = loose ? cleanInput(input) : input.trim();
  const fields = text ? text.split(/\s+/) : [];
  const warnings: FenWarning[] = [];
  const warn = (code: string, message: string) => warnings.push({ code, message });
  if (loose) {
    if (fields.length === 1) {
      fields.push("w", "-", "-", "0", "1");
      warn("assumed_defaults", "Assumed White to move, no castling, no en passant; counters 0 1");
    } else if (fields.length >= 2 && fields.length <= 5) {
      const defaults = ["", "w", "-", "-", "0", "1"];
      const missing = fields.length;
      while (fields.length < 6) fields.push(defaults[fields.length]!);
      warn("missing_fields", `Filled missing FEN fields from field ${missing + 1} with defaults`);
    }
  }
  if (fields.length !== 6) throw new FenError("field_count", "Expected six FEN fields");
  const [placement, turn, rights, ep, halfmove, fullmove] = fields as [string, string, string, string, string, string];
  const ranks = placement.split("/");
  if (ranks.length !== 8) throw new FenError("rank_count", "Expected exactly eight ranks");
  for (const [index, rank] of ranks.entries()) {
    if (/[^pnbrqkPNBRQK1-8]/.test(rank)) throw new FenError("bad_piece", "Unknown piece or digit", { rank: 8 - index });
    const width = [...rank].reduce((sum, ch) => sum + (/[1-8]/.test(ch) ? Number(ch) : 1), 0);
    if (width !== 8) throw new FenError("rank_width", "Rank must contain eight squares", { rank: 8 - index });
  }
  if (turn !== "w" && turn !== "b") throw new FenError("bad_turn", "Side to move must be w or b");
  for (const counter of [halfmove, fullmove]) {
    if (!/^\d+$/.test(counter) || !Number.isSafeInteger(Number(counter))) throw new FenError("bad_counter", "Counters must be non-negative safe integers");
  }
  let fullmoves = Number(fullmove);
  if (fullmoves === 0) {
    if (!loose) throw new FenError("bad_counter", "Fullmove number must be at least 1");
    fullmoves = 1;
    warn("fullmove_zero", "Set fullmove number 0 to 1");
  }
  const board = parseBoardFen(placement).unwrap();
  for (const color of ["white", "black"] as const) {
    if (board.pieces(color, "king").size() !== 1) throw new FenError("kings", "Expected one king per side");
  }
  if (/[pP]/.test(ranks[0]! + ranks[7]!)) throw new FenError("pawns_on_backrank", "Pawns cannot occupy rank 1 or 8");
  for (const color of ["white", "black"] as const) {
    const count = (role: "pawn" | "queen" | "rook" | "bishop" | "knight") => board.pieces(color, role).size();
    if (count("pawn") > 8) throw new FenError("too_many_pawns", `More than eight ${color} pawns`);
    if (board[color].size() > 16) throw new FenError("too_many_pieces", `More than sixteen ${color} pieces`);
    const promotions = Math.max(0, count("queen") - 1) + Math.max(0, count("rook") - 2) + Math.max(0, count("bishop") - 2) + Math.max(0, count("knight") - 2);
    if (promotions + count("pawn") > 8) throw new FenError("impossible_material", `Not enough ${color} pawns could have promoted`);
  }
  if (rights !== "-" && (!/^[KQkq]+$/.test(rights) || new Set(rights).size !== rights.length)) throw new FenError("bad_castling", "Castling field must contain unique KQkq rights or -");
  let castling = "";
  for (const right of rights === "-" ? "" : rights) {
    const white = right === right.toUpperCase();
    const king = board.get(parseSquare(white ? "e1" : "e8"));
    const rook = board.get(parseSquare((right.toLowerCase() === "k" ? "h" : "a") + (white ? "1" : "8"))!);
    const color = white ? "white" : "black";
    if (king?.role === "king" && king.color === color && rook?.role === "rook" && rook.color === color) castling += right;
    else {
      if (!loose) throw new FenError("bad_castling", `Castling right ${right} requires its king and rook on home squares`);
      warn("removed_castling", `Removed castling right ${right}: king or rook is not on its home square`);
    }
  }
  let enPassant = ep;
  if (ep !== "-") {
    const sq = parseSquare(ep);
    const forward = turn === "w" ? 8 : -8;
    const pawn = sq === undefined ? undefined : board.get(sq - forward);
    const valid = sq !== undefined && ep[1] === (turn === "w" ? "6" : "3") && !board.has(sq) && !board.has(sq + forward) && pawn?.role === "pawn" && pawn.color === (turn === "w" ? "black" : "white");
    if (!valid) {
      if (!loose) throw new FenError("bad_en_passant", "En passant square could not follow a double pawn move");
      enPassant = "-";
      warn("removed_en_passant", "Dropped en passant square: no pawn could have just created it");
    }
  }
  // Parse counters separately: chessops limits parsed clocks to four digits.
  const setup = parseFen(`${placement} ${turn} ${castling || "-"} ${enPassant} 0 1`).unwrap();
  setup.halfmoves = Number(halfmove);
  setup.fullmoves = fullmoves;
  const result = Chess.fromSetup(setup);
  if (result.isErr) throw new FenError("opposite_check", "The side not to move is in check");
  const chess = result.value;
  if (isImpossibleCheck(chess)) throw new FenError("impossible_check", "No legal last move could have caused this check");
  if (chess.halfmoves > 100 && loose) warn("fifty_move", "Halfmove clock exceeds 100; the fifty-move rule applies");
  return { chess, warnings };
}

export function serializeFen(chess: Chess): string {
  // Both toSetup and makeFen clamp clocks; serialize the position fields, then our clocks.
  return `${makeFen(chess.toSetup(), { epd: true })} ${chess.halfmoves} ${chess.fullmoves}`;
}

// UCI input remains single-line and strict, independent of tolerant imports.
export function canonicalEngineFen(text: string): string {
  return serializeFen(readFen(text, false).chess);
}
