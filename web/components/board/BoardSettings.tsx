import { Icon } from "../Icon";
import { Piece } from "./Piece";
import { BOARD_THEMES, SOUND_SETS, type BoardPrefs } from "./prefs";
import { playBoardSound, type BoardSound } from "./sounds";

const SAMPLES: BoardSound[] = ["move", "capture", "castle", "check", "promote", "mate"];

/** Board display preferences for the Settings form. Saved as the single `board` settings key. */
export function BoardSettingsFields({ value, onChange }: { value: BoardPrefs; onChange(next: BoardPrefs): void }) {
  const set = <K extends keyof BoardPrefs>(key: K, next: BoardPrefs[K]) => onChange({ ...value, [key]: next });
  return <>
    <div className="theme-picker" role="radiogroup" aria-label="Board colours"><span className="theme-picker-title">Board colours</span>{BOARD_THEMES.map(theme => <label key={theme.value} className="theme-swatch" data-board-theme={theme.value}>
      <input type="radio" name="board-theme" value={theme.value} checked={value.theme === theme.value} onChange={() => set("theme", theme.value)} />
      <svg viewBox="0 0 200 200" aria-hidden="true">{[0, 1, 2, 3].map(i => <rect key={i} x={i % 2 * 100} y={i > 1 ? 100 : 0} width="100" height="100" className={i === 0 || i === 3 ? "square-light" : "square-dark"} />)}<rect x="100" width="100" height="100" className="last-move" /><Piece letter="N" x={100} y={0} /><Piece letter="q" x={0} y={100} /></svg><span>{theme.label}</span></label>)}</div>
    <label>Piece size<select value={value.pieceSize} onChange={e => set("pieceSize", e.target.value as BoardPrefs["pieceSize"])}><option value="small">Small</option><option value="medium">Medium</option><option value="large">Large</option></select></label>
    <label>Coordinates<select value={value.coordinates} onChange={e => set("coordinates", e.target.value as BoardPrefs["coordinates"])}><option value="inside">Inside the board</option><option value="outside">Outside the board</option><option value="off">Hidden</option></select></label>
    <label className="checkbox-label"><input type="checkbox" checked={value.bestMoveArrow} onChange={e => set("bestMoveArrow", e.target.checked)} />Show the engine's best-move arrow on Analyze (A)</label>
    <label className="checkbox-label"><input type="checkbox" checked={value.animation} onChange={e => set("animation", e.target.checked)} />Animate piece moves (always off when the system asks for reduced motion)</label>
    <label className="checkbox-label"><input type="checkbox" checked={value.sounds} onChange={e => set("sounds", e.target.checked)} />Move and capture sounds</label>
    <div className="sound-row"><label>Sound set<select value={value.soundSet} disabled={!value.sounds} onChange={e => { const next = e.target.value as BoardPrefs["soundSet"]; set("soundSet", next); playBoardSound("move", next); }}>{SOUND_SETS.map(item => <option key={item.value} value={item.value}>{item.label}</option>)}</select></label>
      <div className="button-row" role="group" aria-label="Preview sounds">{SAMPLES.map(sound => <button key={sound} type="button" disabled={!value.sounds} onClick={() => playBoardSound(sound, value.soundSet)}><Icon name="sound" />{sound}</button>)}</div></div>
  </>;
}
