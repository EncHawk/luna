import { Icon, type IconName } from "./Icon";
import { useReviewStore } from "../state/review";
const ROUTES: [route: string, label: string, icon: IconName][] = [["analyze", "Analyze", "analyze"], ["train", "Blunder deck", "deck"], ["openings", "Openings", "book"], ["settings", "Settings", "settings"]];
export function AppHeader({ page }: { page: "analyze" | "review" | "train" | "socratic" | "openings" | "settings" }) {
  return <header className="app-header"><a className="brand" href="#/analyze"><span className="brand-mark" aria-hidden="true"><Icon name="luna" /></span><span>Talking Stockfish<small>LOCAL CHESS WORKSPACE</small></span></a>
    <nav aria-label="Main navigation">{ROUTES.map(([route, label, icon]) => <a key={route} href={`#/${route}`} aria-current={page === route ? "page" : undefined}><Icon name={icon} /><span>{label}</span></a>)}<button onClick={() => useReviewStore.getState().openImport()}><Icon name="import" /><span>Import game</span></button></nav>
  </header>;
}
