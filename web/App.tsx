import { OpeningsPage } from "./pages/OpeningsPage";
import { SettingsPage } from "./pages/SettingsPage";
import { StatusBar } from "./components/StatusBar";
import { SocraticPage } from "./pages/SocraticPage";
import { TrainPage } from "./pages/TrainPage";
import { ImportDialog } from "./components/ImportDialog";
import { ReviewPage } from "./pages/ReviewPage";
import { AnalyzePage } from "./pages/AnalyzePage";
import { useEffect, useRef, useState } from "react";
import { startEnginePrefsSync } from "./state/enginePrefs";
import { useSettingsStore } from "./state/settings";
import { useStore } from "./state/store";

export function App() {
  const focusFen = useRef(false);
  const [hash, setHash] = useState(() => window.location.hash);
  useEffect(() => { const update = () => setHash(window.location.hash); window.addEventListener("hashchange", update); return () => window.removeEventListener("hashchange", update); }, []);
  useEffect(() => { const focus = () => { const field = document.getElementById("fen-input"); if (field) field.focus(); else { focusFen.current = true; window.location.hash = "/analyze"; } }; window.addEventListener("talking-stockfish:focus-fen", focus); return () => window.removeEventListener("talking-stockfish:focus-fen", focus); }, []);
  const settings = useSettingsStore(s => s.settings);
  useEffect(() => { void useSettingsStore.getState().load(); void useStore.getState().refreshHealth(); const timer = setInterval(() => void useStore.getState().refreshHealth(), 5000); return () => clearInterval(timer); }, []);
  useEffect(() => startEnginePrefsSync(), []);
  useEffect(() => { document.documentElement.dataset.theme = settings.theme; }, [settings.theme]);
  useEffect(() => { const title = document.querySelector<HTMLElement>("main h1"); if (title) { title.tabIndex = -1; title.id = "page-title"; title.focus(); document.title = `${title.textContent} · Talking Stockfish`; } if (focusFen.current) { focusFen.current = false; window.dispatchEvent(new Event("talking-stockfish:focus-fen")); } }, [hash]);
  const review = /^#\/review\/([^/]+)$/.exec(hash);
  return <><a className="skip-link" href="#page-title" onClick={event => { event.preventDefault(); document.querySelector<HTMLElement>("main h1")?.focus(); }}>Skip to main content</a>{hash === "#/openings" ? <OpeningsPage /> : hash === "#/settings" ? <SettingsPage /> : hash.startsWith("#/socratic") ? <SocraticPage key={hash} query={hash.split("?")[1] ?? ""} /> : hash === "#/train" ? <TrainPage /> : review ? <ReviewPage key={review[1]} id={decodeURIComponent(review[1]!)} /> : <AnalyzePage />}<ImportDialog /><StatusBar /></>;
}
