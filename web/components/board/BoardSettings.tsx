import { BOARD_THEMES, type BoardPrefs } from "./prefs";

/** Board display preferences for the Settings form. Saved as the single `board` settings key. */
export function BoardSettingsFields({ value, onChange }: { value: BoardPrefs; onChange(next: BoardPrefs): void }) {
  const set = <K extends keyof BoardPrefs>(key: K, next: BoardPrefs[K]) => onChange({ ...value, [key]: next });
  return <>
    <label>Board colours<select value={value.theme} onChange={e => set("theme", e.target.value as BoardPrefs["theme"])}>{BOARD_THEMES.map(theme => <option key={theme.value} value={theme.value}>{theme.label}</option>)}</select></label>
    <label>Piece size<select value={value.pieceSize} onChange={e => set("pieceSize", e.target.value as BoardPrefs["pieceSize"])}><option value="small">Small</option><option value="medium">Medium</option><option value="large">Large</option></select></label>
    <label>Coordinates<select value={value.coordinates} onChange={e => set("coordinates", e.target.value as BoardPrefs["coordinates"])}><option value="inside">Inside the board</option><option value="outside">Outside the board</option><option value="off">Hidden</option></select></label>
    <label className="checkbox-label"><input type="checkbox" checked={value.bestMoveArrow} onChange={e => set("bestMoveArrow", e.target.checked)} />Show the engine's best-move arrow on Analyze (A)</label>
    <label className="checkbox-label"><input type="checkbox" checked={value.animation} onChange={e => set("animation", e.target.checked)} />Animate piece moves (always off when the system asks for reduced motion)</label>
    <label className="checkbox-label"><input type="checkbox" checked={value.sounds} onChange={e => set("sounds", e.target.checked)} />Move and capture sounds</label>
  </>;
}
