import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { api } from "../../web/api/client";
import { Board } from "../../web/components/board/Board";
import { EvalGraph } from "../../web/components/EvalGraph";
import { LessonTabs } from "../../web/components/LessonTabs";
import { isEditingTarget, MODAL_SELECTOR, shortcutFor, shortcutListener, type Shortcut } from "../../web/hooks/shortcuts";
import { useReviewStore } from "../../web/state/review";
import { Position } from "../../server/chess/position";
import { parsePgnText } from "../../server/chess/pgn";
import { START_FEN } from "../../shared/constants";
import type { Game, Review } from "../../shared/types";

/** Just enough of an Element for the shortcut listener: tag, attributes, parent and `closest` over simple selectors. */
class Fake {
  readonly tagName: string;
  constructor(tag: string, readonly attrs: Record<string, string> = {}, readonly parent: Fake | null = null) { this.tagName = tag.toUpperCase(); }
  getAttribute(name: string) { return this.attrs[name] ?? null; }
  hasAttribute(name: string) { return name in this.attrs; }
  private is(selector: string) {
    const [, tag = "", rest = ""] = selector.match(/^([a-z]*)(.*)$/)!;
    if (tag && tag.toUpperCase() !== this.tagName) return false;
    return [...rest.matchAll(/\[([\w-]+)(?:=([^\]]*))?\]/g)].every(([, name, value]) => value === undefined ? this.hasAttribute(name!) : this.attrs[name!] === value);
  }
  closest(selectors: string): Fake | null {
    for (let node: Fake | null = this; node; node = node.parent) if (selectors.split(",").some(selector => node!.is(selector.trim()))) return node;
    return null;
  }
}
const asElement = (fake: Fake | null) => fake as unknown as Element;
const frame = new Fake("MAIN"), board = new Fake("svg", { class: "chessboard" }, frame);
const square = new Fake("g", { role: "button", "data-square": "e2", tabindex: "0" }, board);
const navButton = new Fake("button", { "aria-label": "Next move" }, frame);
const textField = new Fake("input", { type: "text" }, frame);

function press(key: string, target: Fake | null, options: { modal?: boolean; defaultPrevented?: boolean; actions?: Partial<Record<Shortcut, () => void>> } = {}) {
  const calls: string[] = []; let prevented = false;
  const actions = options.actions ?? { previous: () => calls.push("previous"), next: () => calls.push("next"), start: () => calls.push("start"), end: () => calls.push("end") };
  const listener = shortcutListener(() => actions, { modalOpen: () => !!options.modal, defaults: {} });
  listener({ key, target, altKey: false, ctrlKey: false, metaKey: false, defaultPrevented: !!options.defaultPrevented, preventDefault: () => { prevented = true; } } as unknown as KeyboardEvent);
  return { calls, prevented };
}

test("arrows navigate from any focus: board squares, nav buttons, the page itself", () => {
  for (const target of [square, board, navButton, frame, null]) {
    expect(press("ArrowLeft", target).calls).toEqual(["previous"]);
    expect(press("ArrowRight", target).calls).toEqual(["next"]);
    expect(press("ArrowUp", target).calls).toEqual(["start"]);
    expect(press("ArrowDown", target).calls).toEqual(["end"]);
  }
  expect(press("ArrowLeft", square).prevented).toBe(true); // no scrolling or native handling alongside navigation
});

test("arrows with no page action keep their native behaviour", () => {
  expect(press("ArrowLeft", square, { actions: {} })).toEqual({ calls: [], prevented: false });
});

test("typing in an input, textarea, select or contenteditable keeps the arrows; clicking a checkbox or button does not", () => {
  const targets = [textField, new Fake("input", {}, frame), new Fake("input", { type: "search" }, frame), new Fake("textarea", {}, frame), new Fake("select", {}, frame),
    new Fake("div", { contenteditable: "true" }, frame), new Fake("span", {}, new Fake("div", { contenteditable: "" }, frame)), new Fake("div", { role: "textbox" }, frame)];
  for (const target of targets) { expect(isEditingTarget(asElement(target))).toBe(true); expect(press("ArrowLeft", target)).toEqual({ calls: [], prevented: false }); }
  for (const target of [new Fake("input", { type: "checkbox" }, frame), new Fake("input", { type: "range" }, frame), new Fake("input", { type: "radio" }, frame), new Fake("div", { contenteditable: "false" }, frame), navButton]) {
    expect(isEditingTarget(asElement(target))).toBe(false); expect(press("ArrowRight", target).calls).toEqual(["next"]);
  }
  expect(press("Escape", textField, { actions: { escape: () => {} } }).prevented).toBe(true); // Escape still leaves a field
});

test("an open modal dialog or the promotion picker owns the arrows", () => {
  for (const key of ["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"]) expect(press(key, square, { modal: true })).toEqual({ calls: [], prevented: false });
  expect(MODAL_SELECTOR).toContain("dialog[open]"); expect(MODAL_SELECTOR).toContain("[aria-modal=true]");
  const picker = new Fake("div", { role: "dialog", "aria-modal": "true" }, board), button = new Fake("button", {}, picker);
  expect(button.closest(MODAL_SELECTOR)).toBe(picker);
  expect(frame.closest("dialog[open]")).toBeNull();
  expect(shortcutFor({ key: "ArrowLeft", altKey: false, ctrlKey: false, metaKey: false }, false, true)).toBeUndefined();
});

test("handled keys are skipped, modifiers pass through, and Space stays native on controls", () => {
  expect(press("ArrowLeft", square, { defaultPrevented: true }).calls).toEqual([]);
  const event = (key: string, ctrlKey: boolean) => { const calls: string[] = []; shortcutListener(() => ({ previous: () => calls.push("p") }), { modalOpen: () => false, defaults: {} })({ key, ctrlKey, altKey: false, metaKey: false, target: square, defaultPrevented: false, preventDefault() {} } as unknown as KeyboardEvent); return calls; };
  expect(event("ArrowLeft", true)).toEqual([]); expect(event("ArrowLeft", false)).toEqual(["p"]);
  expect(press(" ", square, { actions: { playBest: () => {} } }).prevented).toBe(false);
  expect(press(" ", new Fake("input", { type: "checkbox" }, frame), { actions: { playBest: () => {} } }).prevented).toBe(false);
});

// Component-level flow without a DOM: the real listener drives the real Review store, as the page wires it.
const game: Game = { ...parsePgnText("1.e4 e5 2.Nf3 *")[0]!, id: "g", source: "pgn", plyCount: 3 };
const review: Review = { id: "r", gameId: "g", status: "running", depth: 16, multipv: 3, progress: { done: 0, total: 3 }, accuracy: { white: null, black: null }, counts: { best: 0, good: 0, inaccuracy: 0, mistake: 0, blunder: 0, only_move: 0 }, error: null, plies: [] };
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { useReviewStore.getState().stop(); useReviewStore.setState({ review: null, game: null, view: null, selectedPly: 0, error: null }); for (const mock of mocks.splice(0)) mock.mockRestore(); });
test("pressing an arrow after clicking a square changes the ply", async () => {
  useReviewStore.setState({ game, review, selectedPly: 1 });
  mocks.push(spyOn(api, "position").mockImplementation(async input => Position.fromStrictFen(input.fen ?? START_FEN).view()));
  const step = (delta: number) => void useReviewStore.getState().step(delta);
  const listener = shortcutListener(() => ({ previous: () => step(-1), next: () => step(1), start: () => step(-9), end: () => step(9) }), { modalOpen: () => false, defaults: {} });
  // After a click on a square the board keeps no focus (see Board onMouseDown), and even a keyboard-focused square no longer swallows the arrows.
  for (const target of [null, square]) {
    useReviewStore.setState({ selectedPly: 1 });
    const send = (key: string) => listener({ key, target, altKey: false, ctrlKey: false, metaKey: false, defaultPrevented: false, preventDefault() {} } as unknown as KeyboardEvent);
    send("ArrowRight"); await Bun.sleep(5); expect(useReviewStore.getState().selectedPly).toBe(2);
    send("ArrowLeft"); await Bun.sleep(5); expect(useReviewStore.getState().selectedPly).toBe(1);
    send("ArrowDown"); await Bun.sleep(5); expect(useReviewStore.getState().selectedPly).toBe(3);
    send("ArrowUp"); await Bun.sleep(5); expect(useReviewStore.getState().selectedPly).toBe(0);
  }
});

test("components no longer swallow arrow keys: no key handlers on squares, graph or lesson tabs; Tab reaches movable pieces", () => {
  const view = Position.fromStrictFen(START_FEN).view();
  const boardHtml = renderToStaticMarkup(<Board board={view.board} legalMoves={view.legalMoves} turn={view.turn} orientation="w" interactive onMove={() => {}} />);
  expect(boardHtml.match(/tabindex="0"/g)).toHaveLength(new Set(view.legalMoves.map(m => m.from)).size);
  expect(renderToStaticMarkup(<Board board={view.board} legalMoves={view.legalMoves} turn={view.turn} orientation="w" interactive={false} onMove={() => {}} />)).not.toContain('tabindex="0"');
  expect(boardHtml).toContain('data-square="e2"'); expect(boardHtml).toContain('aria-label="e2 white pawn"');
  const graph = renderToStaticMarkup(<EvalGraph plies={[]} total={0} selectedPly={0} onSelect={() => {}} />);
  expect(graph).toContain('role="slider"'); expect(graph).toContain("wherever focus is");
  expect(renderToStaticMarkup(<LessonTabs summary="a" explanation="b" />)).toContain('role="tab"');
});
