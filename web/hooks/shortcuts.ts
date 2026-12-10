import { useEffect, useRef } from "react";
import { useSettingsStore } from "../state/settings";
export type Shortcut = "previous" | "next" | "start" | "end" | "flip" | "engine" | "explain" | "threat" | "fen" | "escape" | "arrows" | "playBest";
export function shortcutFor(event: Pick<KeyboardEvent, "key" | "altKey" | "ctrlKey" | "metaKey">, editing: boolean, modal: boolean): Shortcut | undefined {
  if (event.altKey || event.ctrlKey || event.metaKey || modal || editing && event.key !== "Escape") return;
  return ({ ArrowLeft: "previous", ArrowRight: "next", ArrowUp: "start", ArrowDown: "end", Home: "start", End: "end", a: "arrows", " ": "playBest", f: "flip", e: "engine", x: "explain", t: "threat", "/": "fen", Escape: "escape" } as Record<string, Shortcut>)[event.key.length === 1 ? event.key.toLowerCase() : event.key];
}
export function useShortcuts(actions: Partial<Record<Shortcut, () => void>> = {}) {
  const current = useRef(actions); current.current = actions;
  useEffect(() => {
    const listener = (event: KeyboardEvent) => {
      if (event.defaultPrevented) return;
      const target = event.target instanceof Element ? event.target : null;
      if (target?.closest(".chessboard") && event.key.startsWith("Arrow")) return;
      // Space keeps its native meaning on focused controls and board squares.
      if (event.key === " " && target?.closest("button,a,summary,[role=button],[role=tab],[role=checkbox]")) return;
      const shortcut = shortcutFor(event, !!target?.closest("input,textarea,select,[contenteditable=true],[role=textbox]"), !!document.querySelector("dialog[open]"));
      if (!shortcut) return;
      const defaults = {
        flip: () => document.querySelector<HTMLButtonElement>("[data-flip-board]")?.click(),
        explain: () => document.querySelector<HTMLButtonElement>("[data-explain-action]")?.click(),
        fen: () => window.dispatchEvent(new Event("talking-stockfish:focus-fen")),
      };
      const action = current.current[shortcut] ?? defaults[shortcut as keyof typeof defaults];
      if (action) { event.preventDefault(); action(); }
    };
    window.addEventListener("keydown", listener); return () => window.removeEventListener("keydown", listener);
  }, []);
}
/** Toggles and saves the engine best-move arrow preference. Wire it on Analyze only: it is not a global default. */
export function toggleBestMoveArrow() {
  const { settings, save } = useSettingsStore.getState();
  void save({ board: { ...settings.board, bestMoveArrow: !settings.board.bestMoveArrow } });
}
