import { create } from "zustand";
import { z } from "zod";
import { settingsSchema } from "../../shared/schemas";
import type { Settings } from "../../shared/types";
import { useSettingsStore } from "./settings";

/**
 * Engine knobs (candidate lines, depths, prep budget) live in this browser's localStorage and are the
 * source of truth for the UI. They are mirrored to the server settings so server-side features that
 * read them (review jobs, narrator, opening prep) keep working. Field rules come from `settingsSchema`
 * so the two can never drift.
 */
export const ENGINE_PREFS_KEY = "talking-stockfish:engine-prefs:v1";
const shape = {
  depth: settingsSchema.shape.depth, multipv: settingsSchema.shape.multipv, reviewDepth: settingsSchema.shape.reviewDepth,
  prepDepth: settingsSchema.shape.prepDepth, prepMovetime: settingsSchema.shape.prepMovetime,
};
export const enginePrefsSchema = z.object(shape);
export type EnginePrefs = z.infer<typeof enginePrefsSchema>;
export const ENGINE_PREF_KEYS = Object.keys(shape) as (keyof EnginePrefs)[];
export const DEFAULT_ENGINE_PREFS: EnginePrefs = enginePrefsSchema.parse({});
const patchSchema = z.object({
  depth: shape.depth.removeDefault().optional(), multipv: shape.multipv.removeDefault().optional(), reviewDepth: shape.reviewDepth.removeDefault().optional(),
  prepDepth: shape.prepDepth.removeDefault().optional(), prepMovetime: shape.prepMovetime.removeDefault().optional(),
}).strict();

/** Keeps every valid field of `raw`; invalid or missing fields fall back (a corrupted value never poisons its neighbours). */
export function sanitizeEnginePrefs(raw: unknown, fallback: EnginePrefs = DEFAULT_ENGINE_PREFS): EnginePrefs {
  const source = raw && typeof raw === "object" && !Array.isArray(raw) ? raw as Record<string, unknown> : {};
  const next = { ...fallback };
  for (const key of ENGINE_PREF_KEYS) {
    const parsed = shape[key].removeDefault().safeParse(source[key]);
    if (parsed.success) (next as Record<string, number>)[key] = parsed.data;
  }
  return next;
}
const pick = (source: EnginePrefs): EnginePrefs => Object.fromEntries(ENGINE_PREF_KEYS.map(key => [key, source[key]])) as EnginePrefs;

interface Stored { prefs: EnginePrefs; found: boolean }
function storage(): Storage | undefined { try { return globalThis.localStorage; } catch { return undefined; } }
/** `found` is false when nothing usable is stored (missing key, unparsable JSON, not an object): the caller then seeds. */
export function readStoredEnginePrefs(): Stored {
  const store = storage(); let text: string | null | undefined;
  try { text = store?.getItem(ENGINE_PREFS_KEY); } catch { text = undefined; }
  if (text == null) return { prefs: DEFAULT_ENGINE_PREFS, found: false };
  let raw: unknown;
  try { raw = JSON.parse(text); } catch { return { prefs: DEFAULT_ENGINE_PREFS, found: false }; }
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return { prefs: DEFAULT_ENGINE_PREFS, found: false };
  const prefs = sanitizeEnginePrefs(raw);
  if (JSON.stringify(prefs) !== JSON.stringify(pick(raw as EnginePrefs))) persist(prefs); // repair what we could not read
  return { prefs, found: true };
}
function persist(prefs: EnginePrefs) { try { storage()?.setItem(ENGINE_PREFS_KEY, JSON.stringify(prefs)); } catch { /* private mode / quota: the in-memory value still applies this session */ } }

interface EnginePrefsState {
  prefs: EnginePrefs;
  /** True once the values are the user's (stored earlier, seeded from the server, or edited). */
  seeded: boolean;
  /** Validates and applies a change immediately, then mirrors it to the server. Resolves false when invalid or the mirror failed (the local change stays). */
  set(patch: Partial<EnginePrefs>): Promise<boolean>;
}
const initial = readStoredEnginePrefs();
export const useEnginePrefsStore = create<EnginePrefsState>((set, get) => ({
  prefs: initial.prefs, seeded: initial.found,
  async set(patch) {
    const parsed = patchSchema.safeParse(patch);
    if (!parsed.success) return false;
    const changes = Object.fromEntries(Object.entries(parsed.data).filter(([key, value]) => value !== undefined && get().prefs[key as keyof EnginePrefs] !== value)) as Partial<EnginePrefs>;
    if (!Object.keys(changes).length) return true;
    const prefs = { ...get().prefs, ...changes }; persist(prefs); set({ prefs, seeded: true });
    return useSettingsStore.getState().save(changes);
  },
}));
export const useEnginePrefs = (): EnginePrefs => useEnginePrefsStore(s => s.prefs);
export const getEnginePrefs = (): EnginePrefs => useEnginePrefsStore.getState().prefs;
export const setEnginePrefs = (patch: Partial<EnginePrefs>) => useEnginePrefsStore.getState().set(patch);
/** Re-reads localStorage (cross-tab edits, tests). */
export function reloadEnginePrefs() { const stored = readStoredEnginePrefs(); useEnginePrefsStore.setState({ prefs: stored.prefs, seeded: stored.found }); }

/**
 * Once the server settings first load: a first run adopts them (so existing choices carry over), later
 * runs push any difference to the server (so a failed earlier mirror, or a reset database, heals).
 * Also follows edits made in another tab. Returns a cleanup function.
 */
export function startEnginePrefsSync(): () => void {
  let done = false;
  const reconcile = (server: Settings) => {
    const state = useEnginePrefsStore.getState();
    if (!state.seeded) { const prefs = sanitizeEnginePrefs(server); persist(prefs); useEnginePrefsStore.setState({ prefs, seeded: true }); return; }
    const changes = Object.fromEntries(ENGINE_PREF_KEYS.filter(key => server[key] !== state.prefs[key]).map(key => [key, state.prefs[key]]));
    if (Object.keys(changes).length) void useSettingsStore.getState().save(changes);
  };
  const check = (state: ReturnType<typeof useSettingsStore.getState>) => { if (state.loaded && !done) { done = true; reconcile(state.settings); } };
  check(useSettingsStore.getState());
  const unsubscribe = useSettingsStore.subscribe(check);
  const onStorage = (event: StorageEvent) => { if (event.key === ENGINE_PREFS_KEY || event.key === null) reloadEnginePrefs(); };
  const target = typeof window === "undefined" ? undefined : window;
  target?.addEventListener("storage", onStorage);
  return () => { unsubscribe(); target?.removeEventListener("storage", onStorage); };
}
