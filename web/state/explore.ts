import { create } from "zustand";
import type { GamePly, PositionView } from "../../shared/types";
import { addLine, isMainline, lineEntries, mainContinuation, nodeAt, nodeId, type MoveTree } from "../../shared/move-tree";
import { api } from "../api/client";

/** The game's moves as a main line. A fresh copy: the stored game and review are never touched. */
export function gameTree(plies: readonly GamePly[]): MoveTree {
  const ids: string[] = [], path: string[] = [];
  for (const ply of plies) { path.push(ply.uci); ids.push(nodeId(path)); }
  let children: MoveTree["children"] = [];
  for (let i = plies.length - 1; i >= 0; i--) children = [{ id: ids[i]!, uci: plies[i]!.uci, san: plies[i]!.san, fen: plies[i]!.fenAfter, children }];
  return { children };
}

/**
 * Ephemeral side lines in Review: a private tree (game main line + explored moves) with its own
 * active line and cursor. Exploring never writes to the review store; exit() discards everything.
 */
interface ExploreState {
  active: boolean; gameId: string | null; rootPly: number; initialFen: string;
  tree: MoveTree; line: string[]; cursor: number; view: PositionView | null; loading: boolean; error: string | null;
  /** Starts a side line by playing `uci` after game ply `fromPly`; returns false when `uci` is the game's own move. */
  begin(game: { id: string; initialFen: string; plies: readonly GamePly[] }, fromPly: number, uci: string): Promise<boolean>;
  play(uci: string): Promise<void>;
  goTo(cursor: number): Promise<void>;
  step(delta: number): Promise<void>;
  goToNode(path: string[]): Promise<void>;
  /** Back to the game: discards the side lines. */
  exit(): void;
}
let pending: AbortController | null = null, requested: number | null = null;
const idle = { active: false, gameId: null, rootPly: 0, initialFen: "", tree: { children: [] }, line: [], cursor: 0, view: null, loading: false, error: null };
export const useExploreStore = create<ExploreState>((set, get) => {
  const load = async (task: (signal: AbortSignal) => Promise<Partial<ExploreState>>) => {
    pending?.abort(); const controller = new AbortController(); pending = controller;
    set({ loading: true, error: null });
    try { const result = await task(controller.signal); if (pending === controller) set(result); }
    catch (error) { if (!controller.signal.aborted) set({ error: error instanceof Error ? error.message : String(error) }); }
    finally { if (pending === controller) { pending = null; requested = null; set({ loading: false }); } }
  };
  const at = (tree: MoveTree, path: string[]) => ({ tree, line: [...path, ...mainContinuation(tree, path)], cursor: path.length });
  return {
    ...idle,
    async begin(game, fromPly, uci) {
      if (game.plies[fromPly]?.uci === uci) return false;
      const base = gameTree(game.plies), path = game.plies.slice(0, fromPly).map(p => p.uci);
      const fen = fromPly ? game.plies[fromPly - 1]!.fenAfter : game.initialFen;
      await load(async signal => {
        const view = await api.position({ fen, moves: [uci] }, signal);
        return { active: true, gameId: game.id, rootPly: fromPly, initialFen: game.initialFen, view, ...at(addLine(base, path, view.history!), [...path, uci]) };
      });
      return get().active;
    },
    play: uci => load(async signal => {
      const { view, tree, line, cursor } = get();
      if (!view) return {};
      const next = await api.position({ fen: view.fen, moves: [uci] }, signal), path = [...line.slice(0, cursor), uci];
      const updated = nodeAt(tree, path) ? tree : addLine(tree, path.slice(0, -1), next.history!);
      return { view: next, ...(line[cursor] === uci ? { tree: updated, line, cursor: path.length } : at(updated, path)) };
    }),
    goTo: cursor => load(async signal => {
      const { initialFen, line } = get(), target = Math.max(0, Math.min(cursor, line.length)); requested = target;
      return { view: await api.position({ fen: initialFen, moves: line.slice(0, target) }, signal), cursor: target };
    }),
    step: delta => get().goTo((requested ?? get().cursor) + delta),
    goToNode: path => load(async signal => {
      const { initialFen, tree } = get();
      if (path.length && !nodeAt(tree, path)) return {};
      requested = path.length;
      return { view: await api.position({ fen: initialFen, moves: path }, signal), ...at(tree, path) };
    }),
    exit() { pending?.abort(); pending = null; requested = null; set(idle); },
  };
});
/** Game ply shown while exploring when the cursor sits on the game's own moves; null inside a side line. */
export function exploreGamePly(state: Pick<ExploreState, "active" | "tree" | "line" | "cursor">): number | null {
  if (!state.active) return null;
  return isMainline(state.tree, state.line.slice(0, state.cursor)) ? state.cursor : null;
}
export const exploreLastMove = (state: Pick<ExploreState, "tree" | "line" | "cursor">) => lineEntries(state.tree, state.line.slice(0, state.cursor)).at(-1);
/** The last `back` moves before the cursor, newest first, each with the position it was played from. */
export function explorePlayed(state: Pick<ExploreState, "tree" | "line" | "cursor" | "initialFen">, back: number) {
  const entries = lineEntries(state.tree, state.line.slice(0, state.cursor));
  return Array.from({ length: Math.min(back, entries.length) }, (_, i) => {
    const index = entries.length - 1 - i, entry = entries[index]!;
    return { san: entry.san, uci: entry.uci, fenBefore: entries[index - 1]?.fen ?? state.initialFen };
  });
}
