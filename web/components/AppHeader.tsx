import { useReviewStore } from "../state/review";
export function AppHeader({ page }: { page: "analyze" | "review" | "train" | "socratic" | "openings" | "settings" }) {
  return <header className="app-header"><a className="brand" href="#/analyze"><span className="brand-mark" aria-hidden="true">♞</span><span>Talking Stockfish<small>LOCAL CHESS WORKSPACE</small></span></a>
    <nav aria-label="Main navigation">{[["analyze", "Analyze"], ["train", "Blunder deck"], ["openings", "Openings"], ["settings", "Settings"]].map(([route, label]) => <a key={route} href={`#/${route}`} aria-current={page === route ? "page" : undefined}>{label}</a>)}<button onClick={() => useReviewStore.getState().openImport()}>Import game</button></nav>
  </header>;
}
