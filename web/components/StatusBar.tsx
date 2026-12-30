import { useStore } from "../state/store";
export function StatusBar() {
  const health = useStore(s => s.health), depth = useStore(s => s.analysis.depth);
  return <footer className="status-bar" aria-label="Local service status"><div role="status"><span className={`status-dot ${health?.engine.state === "searching" ? "busy" : health?.ok ? "ready" : "offline-dot"}`} aria-hidden="true" />Stockfish {health?.engine.state ?? "unknown"} · {health?.engine.busy ?? 0}/{health?.engine.poolSize ?? 0} engines busy · Depth {depth} · Luna {!health?.luna ? "unknown" : health.luna.available ? "ready" : "not installed in Ollama"} · Maia {health?.maia.available ? "ready" : "unavailable"}</div>
    <details><summary>Keyboard shortcuts</summary><p>←/→ one ply back/forward (or PV step; at the end of a line → plays Stockfish's best move) · ↑/↓ or Home/End start/end · F flip · E engine · Space play best move · A best-move arrow · X explain · T threat · / FEN · Esc cancel/close.</p><p>Board: right-drag draws an arrow, right-click circles a square; hold Shift (red), Alt/Ctrl (blue) or both (yellow) for other colours; draw it again to erase, left-click clears all.</p><p>Shortcuts leave typing, dialogs and board arrow-key focus alone. In unrevealed guessing/training, X never exposes an answer.</p></details>
  </footer>;
}
