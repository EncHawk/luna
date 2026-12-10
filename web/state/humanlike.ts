import { create } from "zustand";
import type { HumanLike } from "../../shared/types";
import { api } from "../api/client";

interface State {
  rating: number; fen: string | null; data: HumanLike | null; loading: boolean; error: string | null;
  selectRating: (rating: number) => void;
  load: (fen: string, rating: number) => Promise<void>; cancel: () => void;
}
let pending: AbortController | null = null;
export const useHumanStore = create<State>((set, get) => ({
  rating: 1500, fen: null, data: null, loading: false, error: null,
  selectRating: rating => set({ rating }),
  cancel: () => { pending?.abort(); pending = null; set({ fen: null, data: null, loading: false, error: null }); },
  load: async (fen, rating) => {
    get().cancel(); const controller = new AbortController(); pending = controller;
    set({ fen, rating, loading: true });
    try {
      const data = await api.humanlike(fen, rating, controller.signal);
      if (pending === controller) set({ data });
    } catch (error) {
      if (!controller.signal.aborted && pending === controller) set({ error: error instanceof Error ? error.message : "Human comparison failed" });
    } finally { if (pending === controller) { pending = null; set({ loading: false }); } }
  },
}));
