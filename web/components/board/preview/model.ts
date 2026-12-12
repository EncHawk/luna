import { Chess } from "chessops/chess";
import { makeFen, parseFen } from "chessops/fen";
import { parseUci } from "chessops/util";
import { hoverLine, type HoverFrame } from "../moveHover";
import { DEFAULT_MAX_PLIES, type PreviewTarget } from "./types";

export interface PreviewModel { frames: HoverFrame[]; valid: boolean; truncated: boolean }

/**
 * Frames for a preview target. The WHOLE line is validated by `hoverLine` first; an invalid line yields only
 * the starting position (valid:false). Only afterwards is the animation capped to `maxPlies`.
 */
export function previewModel(target: Pick<PreviewTarget, "fenBefore" | "line" | "maxPlies">): PreviewModel {
  const result = hoverLine(target.fenBefore, target.line);
  const cap = Math.max(1, Math.floor(target.maxPlies ?? DEFAULT_MAX_PLIES));
  if (!result.valid || result.frames.length <= cap + 1) return { frames: result.frames, valid: result.valid, truncated: false };
  const frames = result.frames.slice(0, cap + 1);
  frames[cap] = { ...frames[cap]!, caption: `${frames[cap]!.caption} …` };
  return { frames, valid: true, truncated: true };
}

/** FEN after playing `moves` from `fen`; null when anything is unparsable or illegal. */
export function fenAfter(fen: string, moves: readonly string[]): string | null {
  try {
    const chess = Chess.fromSetup(parseFen(fen).unwrap()).unwrap();
    for (const uci of moves) {
      const move = parseUci(uci);
      if (!move || !chess.isLegal(move)) return null;
      chess.play(move);
    }
    return makeFen(chess.toSetup());
  } catch { return null; }
}
