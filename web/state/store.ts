import { create } from "zustand";
import { START_FEN } from "../../shared/constants";
import type { AnalysisProgress, AnalysisResult, Color, EvidencePacket, FenWarning, Health, HistoryEntry, Line, PositionView, Score } from "../../shared/types";
import { streams } from "../api/stream";
import { api, ApiFailure } from "../api/client";

export interface AnalysisState {
  status: "idle" | "loading" | "done" | "error"; lines: Line[]; depth: number; nps: number;
  score: Score | null; terminal: AnalysisResult["terminal"]; error: string | null;
}
interface Preview { line: Line; ply: number; view: PositionView | null; loading: boolean; error: string | null }
interface PositionState {
  evidence: { open: boolean; status: "idle" | "loading" | "done" | "error"; packet: EvidencePacket | null; error: string | null };
  showEvidence: () => Promise<void>;
  closeEvidence: () => void;
  analysis: AnalysisState;
  preview: Preview | null;
  hover: Line | null;
  analysisEnabled: boolean;
  setAnalysisEnabled: (enabled: boolean) => void;
  startAnalysis: () => void;
  stopAnalysis: () => void;
  enterPreview: (line: Line, ply?: number) => Promise<void>;
  stepPreview: (delta: number) => Promise<void>;
  exitPreview: () => void;
  setHover: (line: Line | null) => void;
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
  /** Moves from the last requested cursor so fast or held arrow keys step exactly one ply each. */
  step: (delta: number) => Promise<void>;
  flip: () => void;
  refreshHealth: () => Promise<void>;
}
const describe = (error: unknown) => error instanceof ApiFailure
  ? `${error.code}${error.details.reason ? ` · ${error.details.reason}` : ""}: ${error.message}`
  : error instanceof Error ? error.message : "Request failed";
let evidencePending: AbortController | null = null;
let pending: AbortController | null = null;
let analysisPending: AbortController | null = null, previewPending: AbortController | null = null;
let debounce: ReturnType<typeof setTimeout> | undefined;
let requestedCursor: number | null = null;
const emptyAnalysis = (): AnalysisState => ({ status: "idle", lines: [], depth: 0, nps: 0, score: null, terminal: null, error: null });

export const useStore = create<PositionState>((set, get) => {
  const load = async (task: (signal: AbortSignal) => Promise<Partial<PositionState>>, importing = false) => {
    get().stopAnalysis(); get().exitPreview(); get().closeEvidence();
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
      if (pending === controller) { pending = null; requestedCursor = null; set({ loading: false }); }
    }
  };
  return {
    evidence: { open: false, status: "idle", packet: null, error: null },
    closeEvidence: () => {
      evidencePending?.abort(); evidencePending = null;
      set({ evidence: { open: false, status: "idle", packet: null, error: null } });
    },
    showEvidence: async () => {
      const fen = get().view?.fen; if (!fen) return;
      evidencePending?.abort();
      const controller = new AbortController(); evidencePending = controller;
      set({ evidence: { open: true, status: "loading", packet: null, error: null } });
      try {
        const packet = await api.evidence({ fen }, controller.signal);
        if (evidencePending === controller) set({ evidence: { open: true, status: "done", packet, error: null } });
      } catch (error) {
        if (!controller.signal.aborted && evidencePending === controller) set({ evidence: { open: true, status: "error", packet: null, error: describe(error) } });
      }
    },
    analysisEnabled: true,
    setAnalysisEnabled: enabled => { set({ analysisEnabled: enabled }); if (!enabled) get().stopAnalysis(); },
    analysis: emptyAnalysis(), preview: null, hover: null,
    stopAnalysis: () => {
      clearTimeout(debounce); analysisPending?.abort(); analysisPending = null;
      set({ analysis: { ...get().analysis, status: "idle" } });
    },
    startAnalysis: () => {
      get().stopAnalysis();
      const fen = get().view?.fen;
      if (!fen || !get().analysisEnabled) return;
      const controller = new AbortController(); analysisPending = controller;
      set({ analysis: { ...emptyAnalysis(), status: "loading" } });
      debounce = setTimeout(() => { void (async () => {
        let frame: number | undefined, latest: AnalysisProgress | undefined;
        const apply = (update: AnalysisProgress | AnalysisResult) => {
          if (controller.signal.aborted || analysisPending !== controller) return;
          const final = "fen" in update;
          set({ analysis: { status: final ? "done" : "loading", lines: update.lines, depth: update.depth,
            nps: final ? get().analysis.nps : update.nps, score: final ? update.score : update.lines[0]?.score ?? null,
            terminal: final ? update.terminal : null, error: null } });
        };
        try {
          for await (const update of streams.analysis(fen, controller.signal)) {
            if ("fen" in update) { if (frame !== undefined) cancelAnimationFrame(frame); frame = undefined; latest = undefined; apply(update); }
            else if (typeof requestAnimationFrame === "undefined") apply(update);
            else {
              latest = update;
              if (frame === undefined) frame = requestAnimationFrame(() => { frame = undefined; if (latest) apply(latest); });
            }
          }
        } catch (error) {
          if (!controller.signal.aborted && analysisPending === controller) set({ analysis: { ...get().analysis, status: "error", error: describe(error) } });
        } finally { if (frame !== undefined) cancelAnimationFrame(frame); }
      })(); }, 250);
    },
    setHover: hover => set({ hover }),
    enterPreview: async (line, ply = 1) => {
      get().closeEvidence();
      const fen = get().view?.fen; if (!fen) return;
      previewPending?.abort();
      const controller = new AbortController(); previewPending = controller;
      const target = Math.max(0, Math.min(ply, line.pvUci.length));
      set({ preview: { line, ply: target, view: null, loading: true, error: null }, hover: null });
      try {
        const view = await api.position({ fen, moves: line.pvUci.slice(0, target) }, controller.signal);
        if (previewPending === controller) set({ preview: { line, ply: target, view, loading: false, error: null } });
      } catch (error) {
        if (!controller.signal.aborted) set({ preview: { line, ply: target, view: null, loading: false, error: describe(error) } });
      }
    },
    stepPreview: async delta => { const preview = get().preview; if (preview) await get().enterPreview(preview.line, preview.ply + delta); },
    exitPreview: () => { previewPending?.abort(); previewPending = null; set({ preview: null, hover: null }); },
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
    step: delta => get().goTo((requestedCursor ?? get().cursor) + delta),
    goTo: cursor => load(async signal => {
      const { initialFen, history } = get();
      const target = Math.max(0, Math.min(cursor, history.length)); requestedCursor = target;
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
