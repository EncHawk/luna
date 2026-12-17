import { useShortcuts } from "../hooks/shortcuts";
import { AppHeader } from "../components/AppHeader";
import { SettingsPanel } from "../components/SettingsPanel";
import { useSettingsStore } from "../state/settings";
import { NarratorModels } from "../components/NarratorModels";
export function SettingsPage() {
  useShortcuts();
  const state = useSettingsStore();
  return <main className="settings-page" id="main-content" tabIndex={-1}><AppHeader page="settings" /><div className="intro"><span className="eyebrow">Your local workspace</span><h1>Settings.</h1><p>Preferences are saved in this app’s local SQLite database. Environment variables still configure binaries, runtime limits and directories.</p></div>
    <div className="settings-content" tabIndex={0} aria-label="Settings preferences">{state.loading ? <p role="status">Loading settings…</p> : <SettingsPanel settings={state.settings} models={state.models} saving={state.saving} onSave={state.save} />}
      <p>Coaching gaps stay on this computer. <a href="/api/narration/gaps" download="narration-gaps.jsonl">Export coaching gaps</a> for future training.</p>
      <NarratorModels />
    </div>{state.message && <p role="status">{state.message}</p>}{state.error && <p className="error" role="alert">{state.error} <button onClick={() => void state.load()}>Retry settings</button></p>}
  </main>;
}
