import { useSettingsStore } from "../state/settings";
import type { Level } from "../../shared/types";
export function LevelSelect({ value, onChange, disabled = false }: { value: Level; onChange: (level: Level) => void; disabled?: boolean }) {
  return <label>Explanation level <select aria-label="Explanation level" value={value} disabled={disabled} onChange={e => onChange(e.target.value as Level)}><option value="beginner">Beginner</option><option value="intermediate">Intermediate</option><option value="advanced">Advanced</option></select></label>;
}

export function SharedLevelSelect() {
  const { settings, loaded, saving, save, error } = useSettingsStore();
  return <><LevelSelect value={settings.defaultLevel} disabled={!loaded || saving} onChange={defaultLevel => void save({ defaultLevel })} />{error && <p className="error" role="alert">{error}</p>}</>;
}
