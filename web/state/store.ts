import { create } from "zustand";
import { START_FEN } from "../../shared/constants";
import type { Color, FenWarning, Health, HistoryEntry, PositionView } from "../../shared/types";
import { api, ApiFailure } from "../api/client";

interface PositionState {
  view: PositionView | null;
  initialFen: string;
  history: HistoryEntry[];
  cursor: number;
  orientation: Color;
  loading: boolean;
  error: string | null;
  importError: string | null;
  warnings: FenWarning[];
  health: Health | null;
  reset: () => Promise<void>;
  setFromInput: (input: string) => Promise<void>;
  playMove: (uci: string) => Promise<void>;
  goTo: (cursor: number) => Promise<void>;
  flip: () => void;
  refreshHealth: () => Promise<void>;
}
const describe = (error: unknown) => error instanceof ApiFailure
  ? `${error.code}${error.details.reason ? ` · ${error.details.reason}` : ""}: ${error.message}`
  : error instanceof Error ? error.message : "Request failed";
let pending: AbortController | null = null;

export const useStore = create<PositionState>((set, get) => {
  const load = async (task: (signal: AbortSignal) => Promise<Partial<PositionState>>, importing = false) => {
    pending?.abort();
    const controller = new AbortController();
    pending = controller;
    set({ loading: true, error: null, importError: null });
    try {
      const result = await task(controller.signal);
      if (pending === controller) set(result);
    } catch (error) {
      if (!controller.signal.aborted) set(importing ? { importError: describe(error) } : { error: describe(error) });
    } finally {
      if (pending === controller) { pending = null; set({ loading: false }); }
    }
  };
  return {
    view: null, initialFen: START_FEN, history: [], cursor: 0, orientation: "w", loading: false,
    error: null, importError: null, warnings: [], health: null,
    reset: () => load(async signal => {
      const view = await api.position({ fen: START_FEN }, signal);
      return { view, initialFen: view.fen, history: [], cursor: 0, warnings: [] };
    }),
    setFromInput: input => load(async signal => {
      const result = await api.importFen(input, signal);
      const { warnings, ...view } = result;
      return { view, initialFen: view.fen, history: [], cursor: 0, warnings };
    }, true),
    playMove: uci => load(async signal => {
      const { view, history, cursor } = get();
      if (!view) return {};
      const next = await api.position({ fen: view.fen, moves: [uci] }, signal);
      const updated = [...history.slice(0, cursor), ...next.history!];
      return { view: next, history: updated, cursor: updated.length, warnings: [] };
    }),
    goTo: cursor => load(async signal => {
      const { initialFen, history } = get();
      const target = Math.max(0, Math.min(cursor, history.length));
      const view = await api.position({ fen: initialFen, moves: history.slice(0, target).map(m => m.uci) }, signal);
      return { view, cursor: target };
    }),
    flip: () => set({ orientation: get().orientation === "w" ? "b" : "w" }),
    refreshHealth: async () => {
      try { set({ health: await api.health() }); }
      catch { set({ health: null }); }
    },
  };
});
