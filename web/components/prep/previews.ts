import type { ExploredPosition } from "../../../shared/prep";
import { evalLabel } from "../EvalBar";
import type { PreviewTarget } from "../board/preview";

const EXTRA_PLIES = 6;
/**
 * Preview for an exploration result: the path from the position on the board to the explored position,
 * followed by the best engine continuation found there. When the board is not on a prefix of that path
 * the walk starts from the chapter's initial position instead. Returns plain UCI; validation happens on show.
 */
export function exploredTarget(result: Pick<ExploredPosition, "path" | "analysis">, chapterFen: string, current: { fen: string; path: readonly string[] }): PreviewTarget {
  const onPath = current.path.length <= result.path.length && current.path.every((uci, index) => result.path[index] === uci);
  const walk = onPath ? result.path.slice(current.path.length) : result.path;
  const continuation = result.analysis.lines[0]?.pvUci ?? [];
  const score = result.analysis.score;
  return {
    fenBefore: onPath ? current.fen : chapterFen, line: [...walk, ...continuation], maxPlies: walk.length + EXTRA_PLIES,
    label: walk.length ? `After ${walk.length} ply${walk.length === 1 ? "" : "s"}, then best line` : "Best line here",
    ...(score ? { evalLabel: `${evalLabel(score)} · d${result.analysis.depth}` } : {}),
  };
}
