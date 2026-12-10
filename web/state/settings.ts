import { create } from "zustand";
import { settingsSchema } from "../../shared/schemas";
import type { ModelChoice, Settings, SettingsUpdate } from "../../shared/types";
import { settingsApi } from "../api/settings";
let pending: AbortController | undefined, revision = 0;
export const useSettingsStore = create<{
  settings: Settings; models: ModelChoice[]; loading: boolean; saving: boolean; loaded: boolean; error: string | null; message: string;
  load(): Promise<void>; save(patch: SettingsUpdate): Promise<boolean>;
}>((set, get) => ({
  settings: settingsSchema.parse({}), models: [], loading: false, saving: false, loaded: false, error: null, message: "",
  async load() {
    pending?.abort(); const controller = new AbortController(); pending = controller; const version = ++revision;
    set({ loading: true, error: null });
    try {
      const [settings, models] = await Promise.all([settingsApi.get(controller.signal), settingsApi.models(controller.signal)]);
      if (!controller.signal.aborted && revision === version) set({ settings, models, loaded: true });
    } catch (error) { if (!controller.signal.aborted && revision === version) set({ error: error instanceof Error ? error.message : String(error) }); }
    finally { if (pending === controller) set({ loading: false }); }
  },
  async save(patch) {
    const version = ++revision; set({ saving: true, error: null, message: "" });
    try {
      const settings = await settingsApi.update(patch);
      if (revision === version) set({ settings, loaded: true, message: "Settings saved." });
      return true;
    } catch (error) { if (revision === version) set({ error: error instanceof Error ? error.message : String(error) }); return false; }
    finally { if (revision === version) set({ saving: false }); }
  },
}));
/** The preference alone decides orientation; the side to move never flips the board. */
export function boardOrientation(preference: Settings["orientation"], flipped = false): "w" | "b" {
  return flipped ? preference === "w" ? "b" : "w" : preference;
}
