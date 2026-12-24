import { useEffect, useState } from "react";
import { BoardSettingsFields } from "./board/BoardSettings";
import type { Settings, SettingsUpdate } from "../../shared/types";
import { ENGINE_PREF_KEYS, setEnginePrefs, useEnginePrefs, type EnginePrefs } from "../state/enginePrefs";
export function SettingsPanel({ settings, saving, onSave }: { settings: Settings; saving: boolean; onSave(patch: SettingsUpdate): Promise<boolean> }) {
  // Engine knobs (lines, depths) come from this browser's preferences; everything else from the server settings.
  const engine = useEnginePrefs(), merged = { ...settings, ...engine };
  const [draft, setDraft] = useState<Settings>(merged);
  useEffect(() => setDraft({ ...settings, ...engine }), [settings, engine]);
  const field = <K extends keyof Settings>(key: K, value: Settings[K]) => setDraft(previous => ({ ...previous, [key]: value }));
  return <form className="settings-form" onSubmit={event => {
    event.preventDefault();
    const engineKeys: string[] = ENGINE_PREF_KEYS, changed = Object.entries(draft).filter(([key, value]) => merged[key as keyof Settings] !== value);
    const enginePatch = Object.fromEntries(changed.filter(([key]) => engineKeys.includes(key))) as Partial<EnginePrefs>, patch = Object.fromEntries(changed.filter(([key]) => !engineKeys.includes(key)));
    void (async () => {
      // Applies live and is mirrored to the server first; the remaining fields then save as before.
      if (Object.keys(enginePatch).length) { await setEnginePrefs(enginePatch); if (!Object.keys(patch).length) return; }
      await onSave(patch);
    })();
  }}><fieldset disabled={saving}><legend>Analysis and learning</legend>
    <label>Hint level<select value={draft.defaultLevel} onChange={e => field("defaultLevel", e.target.value as Settings["defaultLevel"])}><option value="beginner">Beginner</option><option value="intermediate">Intermediate</option><option value="advanced">Advanced</option></select></label>
    <label>Analysis depth<input type="number" min={8} max={30} step={1} required value={draft.depth} onChange={e => field("depth", Number(e.target.value))} /></label>
    <label>Candidate lines<input type="number" min={1} max={5} step={1} required value={draft.multipv} onChange={e => field("multipv", Number(e.target.value))} /></label>
    <label>Opening prep depth<input type="number" min={8} max={30} required value={draft.prepDepth} onChange={e => field("prepDepth", Number(e.target.value))} /></label>
    <label>Opening time budget (milliseconds, 0 = depth search)<input type="number" min={0} max={30000} step={100} required value={draft.prepMovetime} onChange={e => field("prepMovetime", Number(e.target.value))} /></label>
    <label>Review depth<input type="number" min={10} max={24} step={1} required value={draft.reviewDepth} onChange={e => field("reviewDepth", Number(e.target.value))} /></label>
    <p className="muted" id="engine-prefs-help">Candidate lines and the depths above are remembered in this browser and apply to Analyze, Review, Train and Socratic as soon as you save. They are also copied to the server settings used by review jobs.</p>
    <label className="checkbox-label"><input type="checkbox" checked={draft.showThreats} onChange={e => field("showThreats", e.target.checked)} />Show opponent threat arrows by default</label>
  </fieldset><fieldset disabled={saving}><legend>Board display</legend><BoardSettingsFields value={draft.board} onChange={board => field("board", board)} /></fieldset><fieldset disabled={saving}><legend>Luna</legend>
    <p>Luna writes every explanation and answers every question in this app, on this computer, through Ollama. To install it, run <code>ollama create luna -f models/luna.Modelfile</code>; set LUNA_MODEL in .env to use another Ollama model.</p>
  </fieldset><fieldset disabled={saving}><legend>Board and appearance</legend>
    <label>Board orientation<select value={draft.orientation} onChange={e => field("orientation", e.target.value as Settings["orientation"])}><option value="w">White at bottom</option><option value="b">Black at bottom</option></select></label>
    <label>Theme<select value={draft.theme} onChange={e => field("theme", e.target.value as Settings["theme"])}><option value="system">Follow system</option><option value="light">Light</option><option value="dark">Dark</option></select></label>
  </fieldset><fieldset disabled={saving} aria-describedby="maia-settings-help"><legend>Human play · lc0 / Maia</legend>
    <label>Human rating<select value={draft.humanRating} onChange={e => field("humanRating", Number(e.target.value))}>{[1100, 1300, 1500, 1700, 1900].map(rating => <option key={rating} value={rating}>{rating}</option>)}</select></label>
    <p id="maia-settings-help">The Human versus engine panel uses this saved rating. Configure LC0_PATH (lc0 0.31.2+) and MAIA_WEIGHTS_DIR in .env, then restart the app. Use original Maia-1 maia-1100/1300/1500/1700/1900.pb.gz files; only installed ratings appear on Analyze. With no lc0 or weights the panel is hidden; service status below shows availability. Installation is optional and never automatic.</p>
  </fieldset>
  <div className="button-row"><button className="primary" disabled={saving}>{saving ? "Saving settings…" : "Save settings"}</button><button type="button" disabled={saving} onClick={() => setDraft(merged)}>Discard edits</button></div></form>;
}
