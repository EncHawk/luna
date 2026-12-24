import { parseComment, parsePgn, startingPosition, type ChildNode, type PgnNodeData } from "chessops/pgn";
import { makeSan, parseSan } from "chessops/san";
import type { Position as NativePosition } from "chessops/chess";
import { AppError } from "../../shared/errors";
import { pgnShapes } from "../../shared/prep";
import { START_FEN } from "../../shared/constants";
import { nodeId } from "../../shared/move-tree";
import type { MoveNode, PgnTree } from "../../shared/types";
import { Position } from "./position";

/** Bounds keep a pasted PGN from building an unbounded tree. */
export const PGN_TREE_LIMITS = { bytes: 1024 * 1024, nodes: 5000, depth: 600 };
const invalid = (ply: number, token: string, reason?: string): never => { throw new AppError("invalid_pgn", `Ply ${ply}: ${token}`, { ply, token, ...(reason ? { reason } : {}) }); };
const commentText = (comments?: string[]) => (comments ?? []).map(c => parseComment(c).text.replace(/\[%prep (?:theory|engine|practice|repertoire|transposition)\]/g, "").trim()).filter(Boolean).join(" ").slice(0, 4000);

/**
 * Parses the first game of a PGN into an analysis tree with side lines, comments and NAGs.
 * Every move of every branch is replayed through the Position wrapper, so only legal moves enter the tree.
 */
export function parsePgnTree(text: string): PgnTree {
  if (new TextEncoder().encode(text).length > PGN_TREE_LIMITS.bytes) throw new AppError("payload_too_large", "PGN exceeds 1 MB");
  const games = parsePgn(text), game = games[0];
  if (!game || (!game.moves.children.length && !game.headers.has("FEN"))) return invalid(0, "No moves found", "empty");
  const variant = game.headers.get("Variant");
  if (variant && variant.toLowerCase() !== "standard") invalid(0, variant, "unsupported_variant");
  const fenHeader = game.headers.get("FEN");
  let root: Position;
  try { root = Position.fromStrictFen(fenHeader ?? START_FEN); } catch { return invalid(0, fenHeader ?? "start", "invalid_start"); }
  const nativeRoot = startingPosition(game.headers);
  if (nativeRoot.isErr) invalid(0, fenHeader ?? "start", "invalid_start");
  const warnings: string[] = [];
  if (games.length > 1) warnings.push(`Loaded the first of ${games.length} games`);
  let count = 0, skippedComments = 0;
  const build = (children: ChildNode<PgnNodeData>[], position: Position, native: NativePosition, parent: string[]): MoveNode[] => children.map(child => {
    const ply = parent.length + 1, token = child.data.san;
    if (++count > PGN_TREE_LIMITS.nodes) invalid(ply, token, "too_many_moves");
    if (ply > PGN_TREE_LIMITS.depth) invalid(ply, token, "too_deep");
    const parsed = parseSan(native, token);
    if (!parsed) return invalid(ply, token, "illegal_move");
    const san = makeSan(native, parsed), move = position.legalMoves().find(m => m.san === san);
    if (!move) return invalid(ply, token, "illegal_move");
    const after = position.play(move.uci), nextNative = native.clone(); nextNative.play(parsed);
    const path = [...parent, move.uci], comment = commentText(child.data.comments), shapes = pgnShapes((child.data.comments ?? []).join(" "));
    const status = /\[%prep (theory|engine|practice|repertoire|transposition)\]/.exec((child.data.comments ?? []).join(" "))?.[1] as MoveNode["prepStatus"];
    if (child.data.startingComments?.length) skippedComments++;
    return { id: nodeId(path), uci: move.uci, san: move.san, fen: after.fen(), ...(comment ? { comment } : {}), ...(shapes.length ? { shapes } : {}), ...(status ? { prepStatus: status } : {}),
      ...(child.data.nags?.length ? { nags: [...new Set(child.data.nags)].filter(n => n >= 1 && n <= 255).slice(0, 8) } : {}),
      children: build(child.children, after, nextNative, path) };
  }).filter((node, i, all) => all.findIndex(other => other.uci === node.uci) === i); // a repeated side line keeps its first copy
  const children = build(game.moves.children, root, nativeRoot.unwrap(), []);
  if (skippedComments) warnings.push(`Skipped ${skippedComments} comment(s) placed before a move`);
  if (game.comments?.length) warnings.push("Skipped the comment before the first move");
  return { initialFen: root.fen(), headers: Object.fromEntries(game.headers), children, warnings };
}
