import { see } from "./see";
import type { Chess } from "chessops/chess";
import { makeSan } from "chessops/san";
import { makeSquare, parseSquare, parseUci, roleToChar } from "chessops/util";
import type { NormalMove, Role } from "chessops/types";
import { AppError, FenError } from "../../shared/errors";
import { PIECE_VALUES } from "../../shared/constants";
import type { Color, Material, Move, Piece, PieceType, PositionView, Square } from "../../shared/types";
import { readFen, serializeFen } from "./fen";

export class Position {
  private constructor(private readonly chess: Chess) {}

  static fromFen(text: string): Position { return new Position(readFen(text, true).chess); }
  static fromStrictFen(text: string): Position { return new Position(readFen(text, false).chess); }
  static importFen(text: string) {
    const { chess, warnings } = readFen(text, true);
    return { position: new Position(chess), warnings };
  }
  get turn(): Color { return this.chess.turn === "white" ? "w" : "b"; }
  fen(): string { return serializeFen(this.chess); }

  legalMoves(): Move[] {
    const result: Move[] = [];
    for (const [from, destinations] of this.chess.allDests()) {
      const piece = this.chess.board.get(from)!;
      for (const internalTo of destinations) {
        const castle = piece.role === "king" && this.chess.board[this.chess.turn].has(internalTo);
        const to = castle ? (internalTo > from ? from + 2 : from - 2) : internalTo;
        const promotions: (Role | undefined)[] = piece.role === "pawn" && (to < 8 || to >= 56) ? ["queen", "rook", "bishop", "knight"] : [undefined];
        for (const promotion of promotions) {
          const internal: NormalMove = promotion ? { from, to, promotion } : { from, to };
          const san = makeSan(this.chess, internal);
          const enPassant = piece.role === "pawn" && to === this.chess.epSquare;
          const captured = enPassant ? "p" : !castle ? this.chess.board.get(to) : undefined;
          const move: Move = { uci: makeSquare(from) + makeSquare(to) + (promotion ? roleToChar(promotion) : ""), san, from: makeSquare(from), to: makeSquare(to), flags: [] };
          if (captured) { move.captured = typeof captured === "string" ? captured : roleToChar(captured.role); move.flags.push("capture"); }
          if (san.endsWith("+") || san.endsWith("#")) move.flags.push("check");
          if (san.endsWith("#")) move.flags.push("mate");
          if (castle) move.flags.push("castle");
          if (enPassant) move.flags.push("enPassant");
          if (promotion) { move.promotion = roleToChar(promotion); move.flags.push("promotion"); }
          result.push(move);
        }
      }
    }
    return result.sort((a, b) => a.uci.localeCompare(b.uci));
  }

  play(uci: string): Position {
    if (!this.legalMoves().some(move => move.uci === uci)) throw new AppError("illegal_move", `Move ${uci} is not legal in this position`, { move: uci });
    const next = this.chess.clone();
    next.play(parseUci(uci)!);
    if (!Number.isSafeInteger(next.halfmoves) || !Number.isSafeInteger(next.fullmoves)) throw new FenError("bad_counter", "Move would exceed the supported counter range");
    return new Position(next);
  }

  see(move: Move | string): number {
    const legal = this.legalMoves().find(m => m.uci === (typeof move === "string" ? move : move.uci));
    if (!legal) throw new AppError("illegal_move", "SEE requires a legal move");
    return see(this.pieces(), legal);
  }

  status() {
    return { check: this.chess.isCheck(), checkmate: this.chess.isCheckmate(), stalemate: this.chess.isStalemate(), insufficientMaterial: this.chess.isInsufficientMaterial(), fiftyMoveRule: this.chess.halfmoves >= 100 };
  }
  board(): (Piece | null)[] {
    return Array.from({ length: 64 }, (_, index) => {
      const piece = this.chess.board.get((7 - Math.floor(index / 8)) * 8 + index % 8);
      return piece ? { type: roleToChar(piece.role), color: piece.color === "white" ? "w" : "b" } : null;
    });
  }
  pieces(): (Piece & { square: Square })[] {
    return [...this.chess.board].map(([sq, piece]) => ({ square: makeSquare(sq), type: roleToChar(piece.role), color: piece.color === "white" ? "w" : "b" }));
  }
  attackers(square: Square, color: Color): Square[] {
    return [...this.chess.kingAttackers(parseSquare(square), color === "w" ? "white" : "black", this.chess.board.occupied)].map(makeSquare);
  }
  defenders(square: Square): Square[] {
    const piece = this.chess.board.get(parseSquare(square));
    return piece ? this.attackers(square, piece.color === "white" ? "w" : "b") : [];
  }
  material(): Material & { counts: Record<Color, Record<PieceType, number>> } {
    const counts: Record<Color, Record<PieceType, number>> = { w: { p: 0, n: 0, b: 0, r: 0, q: 0, k: 0 }, b: { p: 0, n: 0, b: 0, r: 0, q: 0, k: 0 } };
    let white = 0, black = 0;
    for (const piece of this.pieces()) {
      counts[piece.color][piece.type]++;
      if (piece.color === "w") white += PIECE_VALUES[piece.type]; else black += PIECE_VALUES[piece.type];
    }
    return { white, black, balance: white - black, counts };
  }
  view(): PositionView {
    const cells = this.board();
    const { white, black, balance } = this.material();
    const { fiftyMoveRule, ...status } = this.status();
    return {
      fen: this.fen(), turn: this.turn, moveNumber: this.chess.fullmoves,
      board: Array.from({ length: 8 }, (_, rank) => cells.slice(rank * 8, rank * 8 + 8).map(piece => !piece ? "." : piece.color === "w" ? piece.type.toUpperCase() : piece.type).join("")),
      pieces: this.pieces().map(({ square, ...piece }) => ({ sq: square, ...piece })),
      legalMoves: this.legalMoves(), status: { ...status, fiftyMove: fiftyMoveRule }, material: { white, black, balance },
    };
  }
}

export const parseLooseFen = (input: string) => Position.importFen(input);
