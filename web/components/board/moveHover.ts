import { Chess } from "chessops/chess";
import { parseFen } from "chessops/fen";
import { makeSan } from "chessops/san";
import { parseUci, roleToChar } from "chessops/util";
import type { Color } from "../../../shared/types";

export interface MoveRef {
  id: string;
  san: string;
  start: number;
  end: number;
  fenBefore: string;
  line: string[];
  lineSan: string[];
  role: "played" | "refutation" | "better" | "threat";
}
export interface Rect { left: number; top: number; right: number; bottom: number }
export type MoveAnchor = Rect | { x: number; y: number; rect?: Rect };
export interface HoverFrame { board: string[]; turn: Color; caption: string; lastMove?: { uci: string; san: string } }
const emptyBoard = () => Array<string>(8).fill("........");

/** Validate the entire line before playing it; never display an unverified continuation. */
export function hoverLine(fen: string, line: readonly string[]): { frames: HoverFrame[]; valid: boolean } {
  let initial: HoverFrame = { board: emptyBoard(), turn: "w", caption: "Before the move" };
  try {
    const setup = parseFen(fen).unwrap();
    const board = () => Array.from({ length: 8 }, (_, row) => Array.from({ length: 8 }, (_, file) => {
      const piece = setup.board.get((7 - row) * 8 + file);
      if (!piece) return ".";
      const letter = roleToChar(piece.role);
      return piece.color === "white" ? letter.toUpperCase() : letter;
    }).join(""));
    initial = { board: board(), turn: setup.turn === "white" ? "w" : "b", caption: "Before the move" };
    const chess = Chess.fromSetup(setup).unwrap();
    const frames: HoverFrame[] = [initial], captions: string[] = [];
    for (const uci of line) {
      if (!/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(uci)) throw new Error("Bad move");
      const move = parseUci(uci);
      if (!move || !chess.isLegal(move)) throw new Error("Illegal move");
      const san = makeSan(chess, move);
      captions.push(`${chess.turn === "white" ? `${chess.fullmoves}.` : captions.length === 0 ? `${chess.fullmoves}...` : ""}${san}`);
      chess.play(move);
      // The setup's board is separate from the playing position.
      const nextBoard = Array.from({ length: 8 }, (_, row) => Array.from({ length: 8 }, (_, file) => {
        const piece = chess.board.get((7 - row) * 8 + file);
        const letter = piece ? roleToChar(piece.role) : ".";
        return piece?.color === "white" ? letter.toUpperCase() : letter;
      }).join(""));
      frames.push({ board: nextBoard, turn: chess.turn === "white" ? "w" : "b", caption: captions.join(" "), lastMove: { uci, san } });
    }
    return { frames, valid: true };
  } catch { return { frames: [initial], valid: false }; }
}

/** Start with a visible before-position, step every 800ms, and hold the final ply. */
export function playHoverLine(count: number, show: (ply: number) => void) {
  let ply = 0;
  show(0);
  if (count <= 1) return () => {};
  const timer = setInterval(() => { show(++ply); if (ply >= count - 1) clearInterval(timer); }, 800);
  return () => clearInterval(timer);
}

/** Return null when the viewport cannot fit a popup without obscuring its token. */
export function placeHoverBoard(anchor: MoveAnchor, size: { width: number; height: number }, viewport: { width: number; height: number }) {
  const gap = 16, margin = 8;
  // DOMRect also has x/y; check its edges before treating an anchor as a cursor.
  const point = "left" in anchor ? { x: anchor.right, y: anchor.bottom } : anchor;
  const rect = "left" in anchor ? anchor : anchor.rect ?? { left: anchor.x, right: anchor.x, top: anchor.y, bottom: anchor.y };
  const clampX = (x: number) => Math.max(margin, Math.min(x, viewport.width - size.width - margin));
  const clampY = (y: number) => Math.max(margin, Math.min(y, viewport.height - size.height - margin));
  const x = point.x + gap + size.width <= viewport.width - margin ? point.x + gap : point.x - size.width - gap;
  const y = point.y + gap + size.height <= viewport.height - margin ? point.y + gap : point.y - size.height - gap;
  const candidates = [
    [x, y], [point.x + gap, point.y + gap], [point.x - size.width - gap, point.y + gap],
    [point.x + gap, point.y - size.height - gap], [point.x - size.width - gap, point.y - size.height - gap],
    [point.x + gap, rect.bottom + gap], [point.x + gap, rect.top - size.height - gap],
    [rect.right + gap, point.y], [rect.left - size.width - gap, point.y],
  ];
  for (const [x, y] of candidates) {
    const left = clampX(x!), top = clampY(y!);
    const overlaps = left < rect.right + 4 && left + size.width > rect.left - 4 && top < rect.bottom + 4 && top + size.height > rect.top - 4;
    if (!overlaps && left + size.width <= viewport.width - margin && top + size.height <= viewport.height - margin) return { left, top };
  }
  return null;
}

export function hoverMotionPrefs(reduced: boolean) {
  return { animation: !reduced, sounds: false, coordinates: "inside" as const, bestMoveArrow: false };
}
