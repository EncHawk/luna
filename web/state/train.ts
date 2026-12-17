import { create } from "zustand";
import type { Card, CardGradeResult, DeckStats, PositionView } from "../../shared/types";
import { api } from "../api/client";
import { deckApi } from "../api/deck";

interface TrainState {
  due: Card[]; current: Card | null; view: PositionView | null; stats: DeckStats | null;
  guess: string | null; result: CardGradeResult | null; loading: boolean; grading: boolean; error: string | null;
  startedAt: number; load(): Promise<void>; choose(uci: string): void; grade(): Promise<void>; nextCard(): Promise<void>; stop(): void;
}
let pending: AbortController | undefined;
const message = (error: unknown) => error instanceof Error ? error.message : String(error);
export const useTrainStore = create<TrainState>((set, get) => ({
  due: [], current: null, view: null, stats: null, guess: null, result: null, loading: false, grading: false, error: null, startedAt: 0,
  async load() {
    if (get().grading) return;
    pending?.abort(); const controller = new AbortController(); pending = controller;
    set({ loading: true, current: null, view: null, guess: null, result: null, error: null });
    const results = await Promise.allSettled([deckApi.due(controller.signal), deckApi.stats(controller.signal)]);
    if (controller.signal.aborted) return;
    const [due, stats] = results;
    if (stats.status === "fulfilled") set({ stats: stats.value });
    if (due.status === "rejected") { set({ loading: false, error: message(due.reason) }); return; }
    const current = due.value[0] ?? null;
    set({ due: due.value, current, ...(stats.status === "rejected" ? { error: message(stats.reason) } : {}) });
    try {
      const view = current ? await api.position({ fen: current.fen }, controller.signal) : null;
      if (!controller.signal.aborted) set({ view, loading: false, startedAt: Date.now() });
    } catch (error) { if (!controller.signal.aborted) set({ loading: false, error: message(error) }); }
  },
  choose(uci) {
    if (!get().grading && !get().result && get().view?.legalMoves.some(m => m.uci === uci)) set({ guess: uci, error: null });
  },
  async grade() {
    const { current, guess, startedAt, result, grading, loading } = get();
    if (!current || !guess || result || grading || loading) return;
    const controller = new AbortController(); pending = controller;
    set({ grading: true, error: null });
    try {
      const graded = await deckApi.grade(current.id, { move: guess, ms: Math.max(0, Date.now() - startedAt), hintsUsed: 0 }, controller.signal);
      if (controller.signal.aborted) return;
      set({ result: graded, grading: false, due: get().due.filter(c => c.id !== current.id) });
      const stats = await deckApi.stats(controller.signal);
      if (!controller.signal.aborted) set({ stats });
    } catch (error) { if (!controller.signal.aborted) set({ grading: false, error: message(error) }); }
  },
  nextCard: () => get().load(),
  stop() { pending?.abort(); pending = undefined; set({ loading: false, grading: false, current: null, view: null, guess: null, result: null }); },
}));
