import { afterAll, afterEach, beforeEach, expect, spyOn, test } from "bun:test";
import { readFileSync } from "node:fs";
import type { ReactElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { START_FEN } from "../../shared/constants";
import { settingsSchema } from "../../shared/schemas";
import type { AnalysisResult, Line, Settings } from "../../shared/types";
import { Position } from "../../server/chess/position";
import { settingsApi } from "../../web/api/settings";
import { streams, analysisStream } from "../../web/api/stream";
import { SettingsPanel } from "../../web/components/SettingsPanel";
import { AnalyzePage } from "../../web/pages/AnalyzePage";
import {
  DEFAULT_ENGINE_PREFS, ENGINE_PREFS_KEY, getEnginePrefs, reloadEnginePrefs, sanitizeEnginePrefs, setEnginePrefs, startEnginePrefsSync, useEnginePrefsStore,
} from "../../web/state/enginePrefs";
import { useSettingsStore } from "../../web/state/settings";
import { useFlipStore } from "../../web/state/orientation";
import { useReviewStore } from "../../web/state/review";
import { useStore } from "../../web/state/store";

const defaults = settingsSchema.parse({});
const memory = new Map<string, string>();
const fakeStorage = { getItem: (key: string) => memory.get(key) ?? null, setItem: (key: string, value: string) => void memory.set(key, value), removeItem: (key: string) => void memory.delete(key) };
const original = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
const mocks: { mockRestore(): void }[] = [];
/**
 * Server rendering reads zustand's *initial* state, not the live one. Copy the live state into the (otherwise
 * never mutated) initial-state object right before rendering so the static markup reflects what a test set up.
 */
const live = [useStore, useSettingsStore, useEnginePrefsStore, useFlipStore, useReviewStore] as { getInitialState(): object; getState(): object }[];
const pristine = live.map(store => ({ ...store.getInitialState() }));
const render = (node: ReactElement) => { for (const store of live) Object.assign(store.getInitialState(), store.getState()); return renderToStaticMarkup(node); };
const stored = () => JSON.parse(memory.get(ENGINE_PREFS_KEY) ?? "null");
beforeEach(() => {
  memory.clear(); Object.defineProperty(globalThis, "localStorage", { value: fakeStorage, configurable: true, writable: true });
  reloadEnginePrefs(); useSettingsStore.setState({ settings: defaults, loaded: false, error: null, message: "" });
});
afterEach(() => {
  for (const mock of mocks.splice(0)) mock.mockRestore();
  useStore.getState().stopAnalysis(); useStore.setState({ analysis: { status: "idle", lines: [], depth: 0, nps: 0, score: null, terminal: null, error: null } });
  if (original) Object.defineProperty(globalThis, "localStorage", original); else delete (globalThis as { localStorage?: unknown }).localStorage;
  reloadEnginePrefs();
});
afterAll(() => live.forEach((store, index) => Object.assign(store.getInitialState(), pristine[index])));
/** Server stand-in: PUT merges the patch like the real route and returns the full settings. */
function server(initial: Partial<Settings> = {}) {
  let current: Settings = { ...defaults, ...initial };
  const update = spyOn(settingsApi, "update").mockImplementation(async patch => (current = { ...current, ...patch } as Settings));
  mocks.push(update); return { update, get current() { return current; } };
}

test("defaults come from the server schema when nothing is stored", () => {
  expect(getEnginePrefs()).toEqual({ depth: 18, multipv: 3, reviewDepth: 16, prepDepth: 30, prepMovetime: 0 });
  expect(DEFAULT_ENGINE_PREFS).toEqual(getEnginePrefs()); expect(useEnginePrefsStore.getState().seeded).toBe(false); expect(memory.size).toBe(0);
});

test("a change applies immediately, persists across a reload and is mirrored to the server", async () => {
  const backend = server();
  expect(await setEnginePrefs({ multipv: 5, depth: 22 })).toBe(true);
  expect(getEnginePrefs()).toMatchObject({ multipv: 5, depth: 22 }); expect(stored()).toMatchObject({ multipv: 5, depth: 22 });
  expect(backend.update).toHaveBeenCalledTimes(1); expect(backend.update.mock.calls[0]![0]).toEqual({ multipv: 5, depth: 22 });
  expect(useSettingsStore.getState().settings).toMatchObject({ multipv: 5, depth: 22 });
  useEnginePrefsStore.setState({ prefs: DEFAULT_ENGINE_PREFS, seeded: false }); reloadEnginePrefs();
  expect(getEnginePrefs()).toMatchObject({ multipv: 5, depth: 22 }); expect(useEnginePrefsStore.getState().seeded).toBe(true);
});

test("an unchanged value sends nothing; a failed server mirror keeps the local choice", async () => {
  const backend = server();
  expect(await setEnginePrefs({ multipv: 3 })).toBe(true); expect(backend.update).not.toHaveBeenCalled();
  backend.update.mockRejectedValue(new Error("offline"));
  expect(await setEnginePrefs({ multipv: 4 })).toBe(false); expect(getEnginePrefs().multipv).toBe(4); expect(stored().multipv).toBe(4);
});

test("invalid changes are rejected whole and never stored or sent", async () => {
  const backend = server();
  for (const bad of [{ multipv: 6 }, { multipv: 0 }, { multipv: 2.5 }, { depth: 7 }, { depth: 31 }, { reviewDepth: 9 }, { prepMovetime: -1 }, { multipv: Number.NaN }, { multipv: "5" }, { unknown: 1 }, { multipv: 5, depth: 99 }])
    expect(await setEnginePrefs(bad as never)).toBe(false);
  expect(getEnginePrefs()).toEqual(DEFAULT_ENGINE_PREFS); expect(memory.size).toBe(0); expect(backend.update).not.toHaveBeenCalled();
});

test("corrupted storage recovers: bad JSON and non-objects fall back to defaults, bad fields keep their valid neighbours", () => {
  for (const text of ["{not json", "null", "[5]", "42", '"text"']) {
    memory.set(ENGINE_PREFS_KEY, text); reloadEnginePrefs();
    expect(getEnginePrefs()).toEqual(DEFAULT_ENGINE_PREFS); expect(useEnginePrefsStore.getState().seeded).toBe(false);
  }
  memory.set(ENGINE_PREFS_KEY, JSON.stringify({ multipv: 5, depth: "deep", reviewDepth: 99, prepDepth: 12.5, prepMovetime: 250, extra: true })); reloadEnginePrefs();
  expect(getEnginePrefs()).toEqual({ ...DEFAULT_ENGINE_PREFS, multipv: 5, prepMovetime: 250 }); expect(useEnginePrefsStore.getState().seeded).toBe(true);
  expect(stored()).toEqual({ ...DEFAULT_ENGINE_PREFS, multipv: 5, prepMovetime: 250 }); // repaired on disk too
  expect(sanitizeEnginePrefs({ multipv: 2 }, { ...DEFAULT_ENGINE_PREFS, depth: 25 })).toEqual({ ...DEFAULT_ENGINE_PREFS, depth: 25, multipv: 2 });
});

test("without localStorage the preferences still work for the session", async () => {
  delete (globalThis as { localStorage?: unknown }).localStorage; reloadEnginePrefs(); server();
  expect(await setEnginePrefs({ multipv: 4 })).toBe(true); expect(getEnginePrefs().multipv).toBe(4);
  Object.defineProperty(globalThis, "localStorage", { get() { throw new Error("denied"); }, configurable: true });
  reloadEnginePrefs(); expect(getEnginePrefs()).toEqual(DEFAULT_ENGINE_PREFS); expect(await setEnginePrefs({ multipv: 2 })).toBe(true);
});

test("first run seeds from the server settings once they load, then never overrides the browser's choice", async () => {
  const backend = server({ multipv: 5, depth: 24, reviewDepth: 20, prepDepth: 26, prepMovetime: 500 });
  const stop = startEnginePrefsSync();
  expect(getEnginePrefs()).toEqual(DEFAULT_ENGINE_PREFS); // server not loaded yet: nothing adopted, nothing written
  expect(memory.size).toBe(0);
  useSettingsStore.setState({ settings: backend.current, loaded: true });
  expect(getEnginePrefs()).toEqual({ depth: 24, multipv: 5, reviewDepth: 20, prepDepth: 26, prepMovetime: 500 }); expect(stored()).toEqual(getEnginePrefs());
  expect(useEnginePrefsStore.getState().seeded).toBe(true); expect(backend.update).not.toHaveBeenCalled(); stop();
});

test("later runs keep the stored values and push any difference to the server", async () => {
  const backend = server({ multipv: 2, depth: 12 });
  memory.set(ENGINE_PREFS_KEY, JSON.stringify({ ...DEFAULT_ENGINE_PREFS, multipv: 5 })); reloadEnginePrefs();
  useSettingsStore.setState({ settings: backend.current, loaded: true });
  const stop = startEnginePrefsSync(); // settings were already loaded when sync started
  expect(getEnginePrefs()).toMatchObject({ multipv: 5, depth: 18 });
  await Promise.resolve(); expect(backend.update).toHaveBeenCalledTimes(1);
  expect(backend.update.mock.calls[0]![0]).toEqual({ depth: 18, multipv: 5 }); expect(backend.current).toMatchObject({ multipv: 5, depth: 18 });
  stop();
});

test("an edit before the first server load is the user's choice and is not replaced by seeding", async () => {
  const backend = server({ multipv: 2 }); const stop = startEnginePrefsSync();
  await setEnginePrefs({ multipv: 5 });
  useSettingsStore.setState({ settings: { ...backend.current, multipv: 2 }, loaded: true });
  expect(getEnginePrefs().multipv).toBe(5); stop();
});

test("the Settings panel shows the browser preference, not the server value", () => {
  memory.set(ENGINE_PREFS_KEY, JSON.stringify({ ...DEFAULT_ENGINE_PREFS, multipv: 5, depth: 25 })); reloadEnginePrefs();
  const html = render(<SettingsPanel settings={{ ...defaults, multipv: 2, depth: 9 }} models={[]} saving={false} onSave={async () => true} />);
  expect(html).toMatch(/Candidate lines<input[^>]*value="5"/); expect(html).toMatch(/Analysis depth<input[^>]*value="25"/);
});

// ---- Analyze ----
const position = Position.fromFen(START_FEN);
function lines(count: number): Line[] {
  const moves = ["e2e4", "d2d4", "g1f3", "c2c4", "b1c3", "g2g3"].map(uci => position.legalMoves().find(m => m.uci === uci)!);
  return moves.slice(0, count).map((move, index) => ({ rank: index + 1, move, score: { cp: 30 - index, mate: null, winPct: 55 }, depth: 18, pvUci: [move.uci], pvSan: [move.san] }));
}
const view = position.view();
function analyze(count: number) {
  useStore.setState({ view, analysisEnabled: true, analysis: { fen: START_FEN, status: "done", lines: lines(count), depth: 18, nps: 0, score: lines(1)[0]!.score, terminal: null, error: null } });
  return render(<AnalyzePage />);
}
const shown = (html: string) => (html.match(/<ol class="pv-lines"[^>]*>([\s\S]*?)<\/ol>/)?.[1]?.match(/<li\b/g) ?? []).length;

test("Analyze renders 5 lines when the preference is 5, and follows the preference live", async () => {
  server();
  expect(shown(analyze(5))).toBe(3); // default preference is 3 lines
  await setEnginePrefs({ multipv: 5 });
  expect(shown(analyze(5))).toBe(5);
  await setEnginePrefs({ multipv: 2 });
  expect(shown(analyze(5))).toBe(2);
  await setEnginePrefs({ multipv: 1 });
  expect(shown(analyze(5))).toBe(1);
});

test("Analyze asks the engine for the preferred depth and line count, including after a change", async () => {
  server(); const calls: { fen: string; options: unknown }[] = [];
  mocks.push(spyOn(streams, "analysis").mockImplementation(async function* (fen, _signal, options) {
    calls.push({ fen, options }); yield { fen, engine: "Fake", depth: 18, multipv: 5, terminal: null, winner: null, score: lines(1)[0]!.score, lines: lines(5), evidence: null } satisfies AnalysisResult;
  }));
  await setEnginePrefs({ multipv: 5, depth: 22 });
  useStore.setState({ view }); useStore.getState().startAnalysis(); await Bun.sleep(320);
  expect(calls.at(-1)?.options).toEqual({ depth: 22, multipv: 5 });
  await setEnginePrefs({ multipv: 2 }); useStore.getState().startAnalysis(); await Bun.sleep(320);
  expect(calls.at(-1)?.options).toEqual({ depth: 22, multipv: 2 });
});

test("the analysis stream puts depth and multipv in the query only when given", async () => {
  const urls: string[] = [];
  mocks.push(spyOn(globalThis, "fetch").mockImplementation((async (input: RequestInfo | URL) => { urls.push(String(input)); return new Response(`event: done\ndata: ${JSON.stringify({ fen: START_FEN, engine: "Fake", depth: 18, multipv: 1, terminal: null, winner: null, score: lines(1)[0]!.score, lines: lines(1), evidence: null })}\n\n`); }) as never));
  for await (const _ of analysisStream(START_FEN, new AbortController().signal, { depth: 22, multipv: 5 })) {}
  for await (const _ of analysisStream(START_FEN, new AbortController().signal)) {}
  expect(new URL(urls[0]!, "http://x").searchParams.get("depth")).toBe("22"); expect(new URL(urls[0]!, "http://x").searchParams.get("multipv")).toBe("5");
  expect([...new URL(urls[1]!, "http://x").searchParams.keys()]).toEqual(["fen"]);
});

test("Review, Train and Socratic cap their engine lines at the preference; Review jobs and narration request it", () => {
  const read = (path: string) => readFileSync(new URL(`../../web/${path}`, import.meta.url), "utf8");
  for (const page of ["ReviewPage", "TrainPage", "SocraticPage", "AnalyzePage"]) expect(read(`pages/${page}.tsx`)).toMatch(/<PvLines max=\{engine\.multipv\}/);
  expect(read("pages/TrainPage.tsx")).toContain("depth: 8, multipv: engine.multipv");
  expect(read("components/ImportDialog.tsx")).toContain("depth: getEnginePrefs().reviewDepth, multipv: getEnginePrefs().multipv");
  expect(read("components/NarrationPanel.tsx")).toContain("depth: getEnginePrefs().depth, multipv: getEnginePrefs().multipv");
});
