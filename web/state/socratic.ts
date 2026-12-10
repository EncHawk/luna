import { useSettingsStore } from "./settings";
import { create } from "zustand";
import type { GuessResult, SocraticHint, SocraticRound, SocraticStart } from "../../shared/types";
import { socraticApi } from "../api/socratic";
export interface SocraticState {
  status: "idle" | "loading" | "asking" | "revealed";
  round: SocraticRound | null; hints: SocraticHint[]; guess: string | null; result: GuessResult | null;
  busy: "hint" | "guess" | null; error: string | null; confirmed: boolean;
  start(source: SocraticStart): Promise<void>; hint(): Promise<void>; choose(uci: string): void; confirm(): Promise<void>; stop(): void;
}
let pending: AbortController | undefined;
const message = (e: unknown) => e instanceof Error ? e.message : String(e);
export const useSocraticStore = create<SocraticState>((set, get) => ({
  status: "idle", round: null, hints: [], guess: null, result: null, busy: null, error: null, confirmed: false,
  async start(source) {
    pending?.abort(); const controller = new AbortController(); pending = controller;
    set({ status: "loading", round: null, hints: [], guess: null, result: null, busy: null, error: null, confirmed: false });
    try {
      const round = await socraticApi.start(source, controller.signal);
      if (!controller.signal.aborted && pending === controller) set({ status: "asking", round });
    } catch (e) { if (!controller.signal.aborted && pending === controller) set({ status: "idle", error: message(e) }); }
  },
  async hint() {
    const { round, status, hints, busy, confirmed } = get(); if (!round || status !== "asking" || (hints.at(-1)?.level ?? 0) >= 3 || busy || confirmed) return;
    const controller = new AbortController(); pending = controller; set({ busy: "hint", error: null });
    try {
      const preferences = useSettingsStore.getState();
      const hint = await socraticApi.hint(round.handleId, controller.signal, preferences.loaded ? preferences.settings.defaultLevel : undefined);
      if (!controller.signal.aborted && pending === controller) set({ hints: [...get().hints, hint], busy: null });
    } catch (e) { if (!controller.signal.aborted && pending === controller) set({ busy: null, error: message(e) }); }
  },
  choose(uci) {
    const { round, status, busy, confirmed } = get();
    if (status === "asking" && !busy && !confirmed && round?.position.legalMoves.some(m => m.uci === uci)) set({ guess: uci, error: null });
  },
  async confirm() {
    const { round, status, guess, busy } = get(); if (!round || !guess || status !== "asking" || busy) return;
    const controller = new AbortController(); pending = controller; set({ busy: "guess", error: null, confirmed: true });
    try {
      const result = await socraticApi.guess(round.handleId, guess, controller.signal);
      if (!controller.signal.aborted && pending === controller) set({ status: "revealed", result, busy: null });
    } catch (e) { if (!controller.signal.aborted && pending === controller) set({ busy: null, error: message(e) }); }
  },
  stop() { pending?.abort(); pending = undefined; set({ status: "idle", round: null, hints: [], guess: null, result: null, busy: null, error: null, confirmed: false }); },
}));
