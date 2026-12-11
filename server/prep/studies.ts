import { parsePgn, makePgn, parseComment } from "chessops/pgn";
import { AppError } from "../../shared/errors";
import { chapterInputSchema, pgnShapes, type ChapterInput, type Chapter } from "../../shared/prep";
import { START_FEN } from "../../shared/constants";
import { nodeId } from "../../shared/move-tree";
import { moveNodeSchema } from "../../shared/schemas";
import type { MoveNode } from "../../shared/types";
import { Position } from "../chess/position";
import { parsePgnTree } from "../chess/pgn-tree";

export function canonicalChapter(input: ChapterInput): Omit<Chapter, "id" | "revision"> {
  const data = chapterInputSchema.parse(input), root = Position.fromStrictFen(data.initialFen); let count = 0;
  const build = (children: unknown[], p: Position, path: string[]): MoveNode[] => {
    if (path.length > 600 || (path.length === 600 && children.length)) throw new AppError("bad_request", "Chapter exceeds 600 plies");
    const seen = new Set<string>();
    return children.map(raw => {
      if (++count > 5000) throw new AppError("bad_request", "Chapter exceeds 5000 nodes");
      const parsed = moveNodeSchema.omit({ children: true }).safeParse(raw);
      if (!parsed.success || !raw || typeof raw !== "object" || !("children" in raw) || !Array.isArray(raw.children)) throw new AppError("bad_request", "Invalid chapter move node");
      const node = parsed.data, move = p.legalMoves().find(m => m.uci === node.uci);
      if (!move || seen.has(move.uci)) throw new AppError("illegal_move", "Illegal or duplicate chapter move");
      seen.add(move.uci); const next = p.play(move.uci), here = [...path, move.uci];
      return { ...node, id: nodeId(here), san: move.san, fen: next.fen(), children: build(raw.children, next, here) };
    });
  };
  return { studyId: data.studyId, title: data.title, repertoire: data.repertoire, initialFen: root.fen(), headers: data.headers, rootComment: data.rootComment, rootShapes: data.rootShapes, children: build(data.children, root, []) };
}
export function importChapters(pgn: string, studyId: string, repertoire: Chapter["repertoire"] = null): Omit<Chapter, "id" | "revision">[] {
  if (new TextEncoder().encode(pgn).length > 1024 * 1024) throw new AppError("payload_too_large", "PGN exceeds 1 MB");
  const games = parsePgn(pgn); if (!games.length || games.length > 50) throw new AppError("bad_request", "Import 1–50 PGN chapters");
  return games.map((game, index) => {
    if (game.headers.has("Variant") && game.headers.get("Variant")!.toLowerCase() !== "standard") throw new AppError("bad_request", "Only standard chess is supported");
    const tree = game.moves.children.length ? parsePgnTree(makePgn(game)) : { initialFen: Position.fromStrictFen(game.headers.get("FEN") ?? START_FEN).fen(), children: [] };
    const comments = (game.comments ?? []).join(" ");
    return canonicalChapter(chapterInputSchema.parse({ studyId, repertoire: repertoire ?? (game.headers.get("Repertoire") === "w" || game.headers.get("Repertoire") === "b" ? game.headers.get("Repertoire") : null), title: game.headers.get("ChapterName") ?? game.headers.get("Event") ?? `Chapter ${index + 1}`, initialFen: tree.initialFen, children: tree.children, headers: Object.fromEntries(game.headers), rootComment: parseComment(comments).text, rootShapes: pgnShapes(comments) }));
  });
}
