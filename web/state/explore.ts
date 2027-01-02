import { create } from "zustand";
import type { GamePly, PositionView } from "../../shared/types";
import { addLine, isMainline, lineEntries, mainContinuation, nodeAt, nodeId, type MoveTree } from "../../shared/move-tree";
import { api } from "../api/client";
import { carryLine, recallAnalysis, rememberAnalysis, type KnownAnalysis } from "./analysisMemory";
import { findBestMove } from "./bestMove";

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
  active: boolean; gameId: string | null; /** Moves in the game itself: anything past them is a side line, even with no branch. */ gamePlies: number; rootPly: number; initialFen: string;
  tree: MoveTree; line: string[]; cursor: number; view: PositionView | null; loading: boolean; error: string | null;
  /** Stockfish is looking for the move that forward() will play. */
  searching: boolean;
  /** Starts a side line by playing `uci` after game ply `fromPly`; returns false when `uci` is the game's own move. */
  begin(game: { id: string; initialFen: string; plies: readonly GamePly[] }, fromPly: number, uci: string): Promise<boolean>;
  play(uci: string): Promise<void>;
  goTo(cursor: number): Promise<void>;
  step(delta: number): Promise<void>;
  /**
   * One ply forward. At the end of the line, or from game ply `ply` when no side line is open, this plays Stockfish's best
   * move for the side to move: `best`, else the first line already on screen (`known`), else a search.
   */
  forward(from: { game: { id: string; initialFen: string; plies: readonly GamePly[] }; ply: number; best?: string | undefined; known?: KnownAnalysis | null | undefined }): Promise<void>;
  goToNode(path: string[]): Promise<void>;
  /** Back to the game: discards the side lines. */
  exit(): void;
}
let pending: AbortController | null = null, seeking: AbortController | null = null, requested: number | null = null;
const idle = { active: false, gameId: null, gamePlies: 0, rootPly: 0, initialFen: "", tree: { children: [] }, line: [], cursor: 0, view: null, loading: false, searching: false, error: null };
/** The rest of an engine line stays known for the position after its first move, so its score shows at once. */
const carry = (fen: string, uci: string, next: PositionView) => { const rest = carryLine(recallAnalysis(fen), uci, next); if (rest) rememberAnalysis(next.fen, rest); };
export const useExploreStore = create<ExploreState>((set, get) => {
  const load = async (task: (signal: AbortSignal) => Promise<Partial<ExploreState>>) => {
    pending?.abort(); seeking?.abort(); seeking = null; const controller = new AbortController(); pending = controller;
    set({ loading: true, searching: false, error: null });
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
        carry(fen, uci, view);
        return { active: true, gameId: game.id, gamePlies: game.plies.length, rootPly: fromPly, initialFen: game.initialFen, view, ...at(addLine(base, path, view.history!), [...path, uci]) };
      });
      return get().active;
    },
    play: uci => load(async signal => {
      const { view, tree, line, cursor } = get();
      if (!view) return {};
      const next = await api.position({ fen: view.fen, moves: [uci] }, signal), path = [...line.slice(0, cursor), uci];
      carry(view.fen, uci, next);
      const updated = nodeAt(tree, path) ? tree : addLine(tree, path.slice(0, -1), next.history!);
      return { view: next, ...(line[cursor] === uci ? { tree: updated, line, cursor: path.length } : at(updated, path)) };
    }),
    goTo: cursor => load(async signal => {
      const { initialFen, line } = get(), target = Math.max(0, Math.min(cursor, line.length)); requested = target;
      return { view: await api.position({ fen: initialFen, moves: line.slice(0, target) }, signal), cursor: target };
    }),
    step: delta => get().goTo((requested ?? get().cursor) + delta),
    async forward({ game, ply, best, known }) {
      const { active, line, cursor, view, loading, searching } = get();
      if (active && (requested ?? cursor) < line.length) return get().step(1);
      if (loading || searching) return; // a held key waits for the move on its way
      const fen = active ? view!.fen : ply ? game.plies[ply - 1]!.fenAfter : game.initialFen;
      if (!active && known) rememberAnalysis(fen, known);
      let uci = active ? undefined : best ?? known?.lines[0]?.move.uci;
      if (!uci) {
        const controller = new AbortController(); seeking = controller; set({ searching: true, error: null });
        let error: string | null = null;
        try { uci = await findBestMove(fen, controller.signal) ?? undefined; } catch (e) { error = e instanceof Error ? e.message : String(e); }
        if (seeking !== controller) return; // moved elsewhere meanwhile
        seeking = null; set({ searching: false, error });
        if (!uci) return;
      }
      if (active) await get().play(uci); else await get().begin(game, ply, uci);
    },
    goToNode: path => load(async signal => {
      const { initialFen, tree } = get();
      if (path.length && !nodeAt(tree, path)) return {};
      requested = path.length;
      return { view: await api.position({ fen: initialFen, moves: path }, signal), ...at(tree, path) };
    }),
    exit() { pending?.abort(); pending = null; seeking?.abort(); seeking = null; requested = null; set(idle); },
  };
});
/** Game ply shown while exploring when the cursor sits on the game's own moves; null inside a side line. */
export function exploreGamePly(state: Pick<ExploreState, "active" | "gamePlies" | "tree" | "line" | "cursor">): number | null {
  if (!state.active) return null;
  return state.cursor <= state.gamePlies && isMainline(state.tree, state.line.slice(0, state.cursor)) ? state.cursor : null;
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
