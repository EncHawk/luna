import type { Level } from "../../shared/types";
export function LevelSelect({ value, onChange, disabled = false }: { value: Level; onChange: (level: Level) => void; disabled?: boolean }) {
  return <label>Explanation level <select aria-label="Explanation level" value={value} disabled={disabled} onChange={e => onChange(e.target.value as Level)}><option value="beginner">Beginner</option><option value="intermediate">Intermediate</option><option value="advanced">Advanced</option></select></label>;
}
