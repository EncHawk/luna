import { useEffect, useRef } from "react";
import { useSettingsStore } from "../state/settings";
export type Shortcut = "previous" | "next" | "start" | "end" | "flip" | "engine" | "explain" | "threat" | "fen" | "escape" | "arrows" | "playBest";
export function shortcutFor(event: Pick<KeyboardEvent, "key" | "altKey" | "ctrlKey" | "metaKey">, editing: boolean, modal: boolean): Shortcut | undefined {
  if (event.altKey || event.ctrlKey || event.metaKey || modal || editing && event.key !== "Escape") return;
  return ({ ArrowLeft: "previous", ArrowRight: "next", ArrowUp: "start", ArrowDown: "end", Home: "start", End: "end", a: "arrows", " ": "playBest", f: "flip", e: "engine", x: "explain", t: "threat", "/": "fen", Escape: "escape" } as Record<string, Shortcut>)[event.key.length === 1 ? event.key.toLowerCase() : event.key];
}
/** Input types where a key press is not text entry, so arrows must keep navigating after the user clicks them. */
const NON_TEXT_INPUTS = new Set(["button", "checkbox", "color", "file", "image", "radio", "range", "reset", "submit"]);
/** The few elements that own the arrow keys: text entry (input, textarea, select, contenteditable, role=textbox). Clicking anything else never blocks navigation. */
export function isEditingTarget(target: Element | null): boolean {
  const field = target?.closest("input,textarea,select,[contenteditable],[role=textbox]");
  if (!field) return false;
  if (field.tagName === "INPUT") return !NON_TEXT_INPUTS.has((field.getAttribute("type") ?? "text").toLowerCase());
  return field.getAttribute("contenteditable") !== "false";
}
/** A modal dialog, including the board's promotion picker (role=dialog aria-modal), owns the keyboard while it is open. */
export const MODAL_SELECTOR = "dialog[open],[aria-modal=true]";

interface Env { modalOpen(): boolean; defaults: Partial<Record<Shortcut, () => void>> }
/**
 * Builds the window keydown listener. Arrow keys are never skipped because of where focus is (a board square, a nav button,
 * a move-table row, a tab): only text entry and open modals block them, so navigation keeps working after any click.
 */
export function shortcutListener(actions: () => Partial<Record<Shortcut, () => void>>, env: Env) {
  return (event: KeyboardEvent) => {
    if (event.defaultPrevented) return;
    const target = event.target && typeof (event.target as Element).closest === "function" ? event.target as Element : null;
    // Space keeps its native meaning on focused controls and board squares.
    if (event.key === " " && target?.closest("button,a,summary,input,[role=button],[role=tab],[role=checkbox],[role=switch]")) return;
    const shortcut = shortcutFor(event, isEditingTarget(target), env.modalOpen());
    if (!shortcut) return;
    const action = actions()[shortcut] ?? env.defaults[shortcut];
    if (action) { event.preventDefault(); action(); }
  };
}
export function useShortcuts(actions: Partial<Record<Shortcut, () => void>> = {}) {
  const current = useRef(actions); current.current = actions;
  useEffect(() => {
    const listener = shortcutListener(() => current.current, {
      modalOpen: () => !!document.querySelector(MODAL_SELECTOR),
      defaults: {
        flip: () => document.querySelector<HTMLButtonElement>("[data-flip-board]")?.click(),
        explain: () => document.querySelector<HTMLButtonElement>("[data-explain-action]")?.click(),
        fen: () => window.dispatchEvent(new Event("talking-stockfish:focus-fen")),
      },
    });
    window.addEventListener("keydown", listener); return () => window.removeEventListener("keydown", listener);
  }, []);
}
/** Toggles and saves the engine best-move arrow preference. Wire it on Analyze only: it is not a global default. */
export function toggleBestMoveArrow() {
  const { settings, save } = useSettingsStore.getState();
  void save({ board: { ...settings.board, bestMoveArrow: !settings.board.bestMoveArrow } });
}
