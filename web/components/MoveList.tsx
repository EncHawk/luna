import type { GamePly, MoveNode, ReviewPly } from "../../shared/types";
import { gameTree } from "../state/explore";
import { moveListModel, nodeId, type Cell, type MoveTree } from "../state/tree";
import { TreeMoveTable } from "./frame/TreeMoveTable";

export const REVIEW_GLYPH = { best: "", good: "", inaccuracy: "?!", mistake: "?", blunder: "??", only_move: "!" };
const commented = new Set(["inaccuracy", "mistake", "blunder"]);
function reviewComment(result: ReviewPly | undefined) {
  if (!result || !(commented.has(result.classification) || result.flags.length)) return undefined;
  const label = result.classification.replace("_", " ");
  return `${label[0]!.toUpperCase()}${label.slice(1)} (−${result.loss.toFixed(1)}). Best was ${result.bestMove.san}.${result.flags.length ? " Missed a forced mate." : ""}`;
}
/** A display copy of the tree whose game moves carry the review's comments (nothing is stored). */
function withReviewComments(tree: MoveTree, results: Map<number, ReviewPly>): MoveTree {
  const walk = (nodes: MoveNode[], ply: number): MoveNode[] => {
    if (!nodes[0]) return nodes;
    const comment = reviewComment(results.get(ply));
    return [{ ...nodes[0], ...(comment ? { comment } : {}), children: walk(nodes[0].children, ply + 1) }, ...nodes.slice(1)];
  };
  return { children: walk(tree.children, 1) };
}

/**
 * Reviewed game moves as a two-column table with classification glyphs and inline comments. While
 * exploring, `tree` is the ephemeral branch tree and side lines appear inline in parentheses.
 */
export function MoveList({ initialFen, plies, reviewed, current, tree, onSelect, onStart }: {
  initialFen: string; plies: GamePly[]; reviewed: ReviewPly[]; current: string[]; tree?: MoveTree; onSelect(path: string[]): void; onStart(): void;
}) {
  const results = new Map(reviewed.map(p => [p.ply, p]));
  const gameIds = new Set<string>(); const path: string[] = [];
  for (const ply of plies) { path.push(ply.uci); gameIds.add(nodeId(path)); }
  const rows = moveListModel(withReviewComments(tree ?? gameTree(plies), results), current, initialFen);
  const decorate = (cell: Cell) => {
    if (!gameIds.has(nodeId(cell.path))) return { tone: "side-line", srText: "side line, not reviewed" };
    const result = results.get(cell.ply);
    return { glyph: result ? REVIEW_GLYPH[result.classification] : "", tone: result?.classification ?? "pending",
      title: result ? `${result.classification}: ${result.loss.toFixed(1)} points lost` : "Awaiting review", srText: result?.classification ?? "pending" };
  };
  return <TreeMoveTable label="Game moves" rows={rows} atStart={current.length === 0} onSelect={onSelect} onStart={onStart} startLabel="Starting position" decorate={decorate} />;
}
