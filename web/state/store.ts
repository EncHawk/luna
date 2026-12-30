import { create } from "zustand";
import { START_FEN } from "../../shared/constants";
import type { AnalysisProgress, AnalysisResult, Color, EvidencePacket, FenWarning, Health, HistoryEntry, Line, PositionView, Score } from "../../shared/types";
import { streams } from "../api/stream";
import { api, ApiFailure } from "../api/client";
import { getEnginePrefs } from "./enginePrefs";
import { carryLine, mergeAnalysis, recallAnalysis, rememberAnalysis } from "./analysisMemory";
import { addLine, deleteNode, EMPTY_TREE, lineEntries, mainContinuation, nodeAt, promoteNode, setComment, toggleNag, treeToPgn, type MoveTree } from "../../shared/move-tree";

export interface AnalysisState {
  /** Position these lines were computed for (lets previews build their start position safely). */
  fen?: string;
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
  /** Forward was pressed at the end of the line: the engine's best move is played once the search is deep enough. */
  wantsBest: boolean;
  /** One ply forward; at the end of the line this plays the engine's best move for the side to move. */
  forward: () => Promise<void>;
  enterPreview: (line: Line, ply?: number) => Promise<void>;
  stepPreview: (delta: number) => Promise<void>;
  exitPreview: () => void;
  setHover: (line: Line | null) => void;
  view: PositionView | null;
  initialFen: string;
  /** Analysis tree: main line plus side lines, comments and NAGs. Ids are uci paths. */
  tree: MoveTree;
  /** The active line as uci moves (the selected path plus its main continuation). */
  line: string[];
  /** Entries of the active line (derived from tree + line); arrows step through it one ply at a time. */
  history: HistoryEntry[];
  cursor: number;
  /** PGN headers kept from an imported game for export. */
  headers: Record<string, string>;
  opening: { eco: string; name: string; ply: number } | null;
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
  /** Select any tree node by its uci path; the active line becomes that path plus its main continuation. */
  goToNode: (path: string[]) => Promise<void>;
  setComment: (path: string[], text: string) => void;
  toggleNag: (path: string[], nag: number) => void;
  promoteVariation: (path: string[]) => void;
  deleteVariation: (path: string[]) => Promise<void>;
  /** Replace the analysis with the first game of a PGN (side lines, comments and NAGs included); returns an error message or null. */
  loadPgn: (pgn: string) => Promise<string | null>;
  exportPgn: () => string;
  refreshOpening: () => Promise<void>;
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
let openingPending: AbortController | null = null, openingsAvailable = true;
const lineState = (tree: MoveTree, line: string[]) => ({ tree, line, history: lineEntries(tree, line) });
const fresh = () => ({ tree: EMPTY_TREE, line: [] as string[], history: [] as HistoryEntry[], cursor: 0, headers: {}, opening: null });
let requestedCursor: number | null = null;
/** Depth a running search must reach before Forward plays its first line, so a quick press never plays a shallow guess. */
export const BEST_MOVE_DEPTH = 12;
const emptyAnalysis = (): AnalysisState => ({ status: "idle", lines: [], depth: 0, nps: 0, score: null, terminal: null, error: null });

export const useStore = create<PositionState>((set, get) => {
  const load = async (task: (signal: AbortSignal) => Promise<Partial<PositionState>>, importing = false) => {
    set({ wantsBest: false });
    get().stopAnalysis(); get().exitPreview(); get().closeEvidence();
    pending?.abort();
    const controller = new AbortController();
    pending = controller;
    set({ loading: true, error: null, importError: null });
    try {
      const result = await task(controller.signal);
      if (pending === controller) { set(result); void get().refreshOpening(); }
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
    setAnalysisEnabled: enabled => { set({ analysisEnabled: enabled, wantsBest: false }); if (!enabled) get().stopAnalysis(); },
    analysis: emptyAnalysis(), preview: null, hover: null,
    stopAnalysis: () => {
      clearTimeout(debounce); analysisPending?.abort(); analysisPending = null;
      set({ analysis: { ...get().analysis, status: "idle" } });
    },
    startAnalysis: () => {
      get().stopAnalysis();
      const { view, history, cursor, initialFen } = get(), fen = view?.fen;
      if (!fen || !get().analysisEnabled) return;
      const { depth, multipv } = getEnginePrefs(), known = recallAnalysis(fen);
      if (known && known.depth >= depth && known.multipv >= multipv) { // already answered: nothing to search
        set({ analysis: { ...emptyAnalysis(), status: "done", fen, depth: known.depth, score: known.score, lines: known.lines.slice(0, multipv) } });
        return;
      }
      const played = cursor ? history[cursor - 1] : undefined;
      const shown = known ?? (played?.fen === fen ? carryLine(recallAnalysis(cursor > 1 ? history[cursor - 2]!.fen : initialFen), played.uci, view) : null);
      const controller = new AbortController(); analysisPending = controller;
      set({ analysis: { ...emptyAnalysis(), status: "loading", fen, ...(shown ? { depth: shown.depth, score: shown.score, lines: shown.lines.slice(0, multipv) } : {}) } });
      debounce = setTimeout(() => { void (async () => {
        let frame: number | undefined, latest: AnalysisProgress | undefined;
        const apply = (update: AnalysisProgress | AnalysisResult) => {
          if (controller.signal.aborted || analysisPending !== controller) return;
          const final = "fen" in update, found = { lines: update.lines, depth: update.depth, score: final ? update.score : update.lines[0]?.score ?? null };
          rememberAnalysis(fen, { ...found, multipv });
          set({ analysis: { fen, status: final ? "done" : "loading", ...(final ? found : mergeAnalysis(shown, found, multipv)),
            nps: final ? get().analysis.nps : update.nps,
            terminal: final ? update.terminal : null, error: null } });
        };
        try {
          for await (const update of streams.analysis(fen, controller.signal, { depth, multipv })) {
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
    wantsBest: false,
    forward: async () => {
      const { cursor, history, analysis, analysisEnabled, view, loading } = get();
      if ((requestedCursor ?? cursor) < history.length) { await get().step(1); return; }
      if (!analysisEnabled || !loading && !view?.legalMoves.length) return;
      set({ wantsBest: true }); // the subscription below plays it, now or when the search gets there
      if (get().wantsBest && !loading && analysis.status !== "loading") get().startAnalysis();
    },
    setHover: hover => set({ hover }),
    enterPreview: async (line, ply = 1) => {
      set({ wantsBest: false });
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
    exitPreview: () => { previewPending?.abort(); previewPending = null; set({ preview: null, hover: null, wantsBest: false }); },
    view: null, initialFen: START_FEN, ...fresh(), orientation: "w", loading: false,
    error: null, importError: null, warnings: [], health: null,
    reset: () => load(async signal => {
      const view = await api.position({ fen: START_FEN }, signal);
      return { view, initialFen: view.fen, ...fresh(), warnings: [] };
    }),
    setFromInput: input => load(async signal => {
      const result = await api.importFen(input, signal);
      const { warnings, ...view } = result;
      return { view, initialFen: view.fen, ...fresh(), warnings };
    }, true),
    // Playing from an earlier ply never truncates: an existing move is re-entered, a new one becomes a side line.
    playMove: uci => load(async signal => {
      const { view, tree, line, cursor } = get();
      if (!view) return {};
      const next = await api.position({ fen: view.fen, moves: [uci] }, signal);
      const path = [...line.slice(0, cursor), uci];
      const updated = nodeAt(tree, path) ? tree : addLine(tree, path.slice(0, -1), next.history!);
      const active = line[cursor] === uci ? line : [...path, ...mainContinuation(updated, path)];
      return { view: next, ...lineState(updated, active), cursor: path.length, warnings: [] };
    }),
    step: delta => get().goTo((requestedCursor ?? get().cursor) + delta),
    goTo: cursor => load(async signal => {
      const { initialFen, history } = get();
      const target = Math.max(0, Math.min(cursor, history.length)); requestedCursor = target;
      const view = await api.position({ fen: initialFen, moves: history.slice(0, target).map(m => m.uci) }, signal);
      return { view, cursor: target };
    }),
    goToNode: path => load(async signal => {
      const { initialFen, tree } = get();
      if (path.length && !nodeAt(tree, path)) return {};
      requestedCursor = path.length;
      const view = await api.position({ fen: initialFen, moves: path }, signal);
      return { view, ...lineState(tree, [...path, ...mainContinuation(tree, path)]), cursor: path.length };
    }),
    setComment: (path, text) => set({ tree: setComment(get().tree, path, text) }),
    toggleNag: (path, nag) => set({ tree: toggleNag(get().tree, path, nag) }),
    promoteVariation: path => { const { tree, line } = get(); set(lineState(promoteNode(tree, path), line)); },
    deleteVariation: async path => {
      const { tree, line, cursor } = get();
      if (!path.length) return;
      const pruned = deleteNode(tree, path), current = line.slice(0, cursor);
      const inside = path.every((uci, i) => current[i] === uci);
      if (inside) { set({ tree: pruned }); await get().goToNode(path.slice(0, -1)); return; }
      const through = path.every((uci, i) => line[i] === uci);
      set(lineState(pruned, through ? [...current, ...mainContinuation(pruned, current)] : line));
    },
    loadPgn: async pgn => {
      let parsed: Awaited<ReturnType<typeof api.pgnTree>>;
      try { parsed = await api.pgnTree(pgn); } catch (error) { return describe(error); }
      const tree = { children: parsed.children };
      await load(async signal => ({ view: await api.position({ fen: parsed.initialFen }, signal), initialFen: parsed.initialFen,
        ...lineState(tree, mainContinuation(tree, [])), cursor: 0, headers: parsed.headers, warnings: parsed.warnings.map(message => ({ code: "pgn", message })) }));
      return get().error;
    },
    exportPgn: () => { const { tree, initialFen, headers } = get(); return treeToPgn(tree, initialFen, headers); },
    refreshOpening: async () => {
      if (!openingsAvailable) return;
      const { initialFen, history, cursor } = get();
      openingPending?.abort(); const controller = new AbortController(); openingPending = controller;
      try {
        const result = await api.opening([initialFen, ...history.slice(0, cursor).map(m => m.fen)], controller.signal);
        openingsAvailable = result.available;
        if (openingPending === controller) set({ opening: result.opening });
      } catch { if (openingPending === controller) set({ opening: null }); }
    },
    flip: () => set({ orientation: get().orientation === "w" ? "b" : "w" }),
    refreshHealth: async () => {
      try { set({ health: await api.health() }); }
      catch { set({ health: null }); }
    },
  };
});

useStore.subscribe(state => {
  const { wantsBest, loading, preview, view, analysis, cursor, history } = state;
  if (!wantsBest || loading || preview || !view) return;
  if (cursor < history.length) { void state.step(1); return; } // the position that just loaded already has a next move
  if (!view.legalMoves.length || analysis.status === "error") { useStore.setState({ wantsBest: false }); return; }
  const uci = analysis.fen === view.fen ? analysis.lines[0]?.pvUci[0] : undefined;
  if (uci && (analysis.status === "done" || analysis.depth >= BEST_MOVE_DEPTH)) void state.playMove(uci);
});
