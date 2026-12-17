import { create } from "zustand";
import type { Game, PositionView, Review } from "../../shared/types";
import { api } from "../api/client";
import { reviewApi, reviewStreams } from "../api/review";
let loading: AbortController | undefined, selection: AbortController | undefined;
let requested: number | null = null;
interface ReviewState {
  importOpen: boolean; pgnDraft: string | null; review: Review | null; game: Game | null; selectedPly: number; view: PositionView | null; error: string | null;
  openImport(): void; openPgn(pgn: string): void; closeImport(): void; load(id: string): Promise<void>; select(ply: number): Promise<void>; step(delta: number): Promise<void>; stop(): void; cancel(): Promise<void>;
}
export const useReviewStore = create<ReviewState>((set, get) => ({
  importOpen: false, pgnDraft: null, review: null, game: null, selectedPly: 0, view: null, error: null,
  openImport: () => set({ importOpen: true, pgnDraft: null }), openPgn: pgn => set({ importOpen: true, pgnDraft: pgn }), closeImport: () => set({ importOpen: false, pgnDraft: null }),
  async load(id) {
    get().stop(); const controller = new AbortController(); loading = controller;
    set({ review: null, game: null, view: null, selectedPly: 0, error: null });
    try {
      const review = await reviewApi.get(id, controller.signal), game = await reviewApi.game(review.gameId, controller.signal);
      if (controller.signal.aborted) return;
      set({ review, game }); await get().select(0);
      if (!["queued", "running"].includes(review.status)) return;
      for await (const event of reviewStreams.events(id, controller.signal)) {
        if (controller.signal.aborted) return;
        const current = get().review; if (!current || current.id !== id) return;
        if (event.event === "progress") set({ review: { ...current, status: "running", progress: event.data } });
        if (event.event === "move") {
          const plies = [...current.plies.filter(p => p.ply !== event.data.ply), event.data].sort((a, b) => a.ply - b.ply);
          set({ review: { ...current, plies } });
        }
        if (event.event === "done") set({ review: event.data });
      }
    } catch (error) { if (!controller.signal.aborted) set({ error: error instanceof Error ? error.message : String(error) }); }
  },
  // Steps count from the last requested ply, so fast or held arrow keys move exactly one ply each.
  step(delta) { const game = get().game; if (!game) return Promise.resolve(); return get().select(Math.max(0, Math.min(game.plies.length, (requested ?? get().selectedPly) + delta))); },
  async select(ply) {
    const game = get().game; if (!game) return;
    const entry = ply === 0 ? null : game.plies[ply - 1]; if (ply !== 0 && !entry) return;
    selection?.abort(); const controller = new AbortController(); selection = controller; requested = ply;
    try {
      const view = await api.position({ fen: entry?.fenAfter ?? game.initialFen }, controller.signal);
      if (!controller.signal.aborted && get().game?.id === game.id) set({ selectedPly: ply, view });
    } catch (error) { if (!controller.signal.aborted) set({ error: String(error) }); }
    finally { if (selection === controller) requested = null; }
  },
  stop() { loading?.abort(); selection?.abort(); },
  async cancel() {
    const review = get().review; if (!review) return;
    try { await reviewApi.cancel(review.id); const result = await reviewApi.get(review.id); if (get().review?.id === review.id) set({ review: result }); }
    catch (error) { if (get().review?.id === review.id) set({ error: String(error) }); }
  },
}));
