import { createRoot } from "react-dom/client";
import { flushSync } from "react-dom";
import { Board } from "../../web/components/board/Board";
import { setAudioFactory } from "../../web/components/board/sounds";
import { useShortcuts } from "../../web/hooks/shortcuts";
import { useSettingsStore } from "../../web/state/settings";
import { START_FEN } from "../../shared/constants";
import type { Color, PositionView, Settings, Square } from "../../shared/types";
import "../../web/styles/tokens.css";
import "../../web/styles/board.css";

const root = createRoot(document.getElementById("board")!);
let view: PositionView, orientation: Color = "w", generation = 0, pending: Promise<void> | null = null, played: string[] = [];
let bestMove: { from: Square; to: Square } | null = null, shortcutHits: string[] = [];
const frame = () => new Promise<void>(resolve => setTimeout(resolve, 30));
async function api(fen: string, moves?: string[]): Promise<PositionView> {
  const response = await fetch("/api/position", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ fen, ...(moves ? { moves } : {}) }) });
  if (!response.ok) throw new Error("Position request failed"); return response.json();
}
function Harness() {
  useShortcuts({ playBest: () => shortcutHits.push("playBest"), start: () => shortcutHits.push("start"), end: () => shortcutHits.push("end") });
  const check = view.status.check ? view.pieces.find(p => p.type === "k" && p.color === view.turn)?.sq : undefined;
  return <>
    <Board key={generation} board={view.board} turn={view.turn} orientation={orientation} legalMoves={view.legalMoves} interactive bestMove={bestMove}
      {...(view.lastMove ? { lastMove: view.lastMove } : {})} {...(check ? { check } : {})}
      onMove={uci => { played.push(uci); pending = api(view.fen, [uci]).then(next => { view = next; draw(); }); }} />
    <button id="focus-button">A focused button</button>
  </>;
}
function draw() { flushSync(() => root.render(<Harness />)); }
function prefs(board: Partial<Settings["board"]>) {
  const settings = useSettingsStore.getState().settings;
  flushSync(() => useSettingsStore.setState({ settings: { ...settings, board: { ...settings.board, ...board } } }));
}
async function mount(fen: string, side: Color = "w") { generation++; orientation = side; view = await api(fen); played = []; pending = null; bestMove = null; draw(); await frame(); }
function point(square: string) {
  const group = document.querySelector<SVGGElement>(`[data-square="${square}"]`)!;
  const rect = group.querySelector("rect")!.getBoundingClientRect(); return { group, x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
}
type Mods = { shiftKey?: boolean; altKey?: boolean };
function pointer(target: Element, type: string, at: { x: number; y: number }, button = 0, mods: Mods = {}) {
  target.dispatchEvent(new PointerEvent(type, { bubbles: true, composed: true, pointerType: "mouse", pointerId: 1, isPrimary: true, button, buttons: type === "pointerup" ? 0 : button === 2 ? 2 : 1, clientX: at.x, clientY: at.y, ...mods }));
}
async function rightDrag(from: string, to: string, mods: Mods = {}) {
  const a = point(from), b = point(to);
  pointer(a.group, "pointerdown", a, 2, mods); await frame();
  pointer(b.group, "pointermove", b, 2, mods); await frame();
  pointer(b.group, "pointerup", b, 2, mods); await frame();
}
async function tap(square: string) { const p = point(square); pointer(p.group, "pointerdown", p); pointer(p.group, "pointerup", p); pointer(p.group, "click", p); await frame(); }
const shapes = () => [...document.querySelectorAll("[data-shape]")].map(el => el.getAttribute("data-shape"));
function assert(value: unknown, message: string): asserts value { if (!value) throw new Error(message); }
async function until(test: () => unknown, message: string) { const deadline = performance.now() + 2000; while (!test()) { if (performance.now() > deadline) throw new Error(message); await frame(); } }

async function run() {
  const capture = Element.prototype.setPointerCapture; Element.prototype.setPointerCapture = () => {};
  const originalMatch = window.matchMedia;
  const cases: { name: string; passed: boolean; error?: string }[] = [];
  const check = async (name: string, work: () => Promise<void>) => {
    try { await work(); cases.push({ name, passed: true }); } catch (error) { cases.push({ name, passed: false, error: ` — ${String(error)}` }); }
    prefs({ theme: "green", pieceSize: "large", coordinates: "inside", animation: true, sounds: false, bestMoveArrow: true });
    window.matchMedia = originalMatch;
    const row = document.createElement("li"); row.textContent = `${cases.at(-1)!.passed ? "PASS" : "FAIL"}: ${name}${cases.at(-1)!.error ?? ""}`; document.getElementById("cases")!.append(row);
  };
  try {
    await check("right-drag draws a green arrow; modifiers pick red, blue and yellow", async () => {
      await mount(START_FEN);
      await rightDrag("e2", "e4"); assert(shapes().includes("e2e4green"), `green arrow missing: ${shapes()}`);
      await rightDrag("d2", "d4", { shiftKey: true }); assert(shapes().includes("d2d4red"), "red arrow missing");
      await rightDrag("c2", "c4", { altKey: true }); assert(shapes().includes("c2c4blue"), "blue arrow missing");
      await rightDrag("b1", "c3", { shiftKey: true, altKey: true }); assert(shapes().includes("b1c3yellow"), "yellow arrow missing");
      assert(!document.querySelector(".chessboard")!.dispatchEvent(new MouseEvent("contextmenu", { bubbles: true, cancelable: true })), "context menu was not suppressed");
    });
    await check("right-click circles a square; drawing it again erases it", async () => {
      await mount(START_FEN);
      await rightDrag("d5", "d5"); assert(shapes().includes("d5green"), "circle missing");
      assert(document.querySelector('circle[data-shape="d5green"]'), "circle is not a circle");
      await rightDrag("d5", "d5"); assert(!shapes().includes("d5green"), "circle was not erased");
    });
    await check("left-click clears drawings, and drawings never survive a move", async () => {
      await mount(START_FEN);
      await rightDrag("e2", "e4"); await tap("a3"); assert(shapes().length === 0, "left click did not clear");
      // Play by keyboard so no left click is involved: only the position change may clear the arrow.
      await rightDrag("e2", "e4"); assert(shapes().includes("e2e4green"), "arrow not drawn");
      for (const square of ["g1", "f3"]) { point(square).group.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true })); await frame(); }
      await pending; await frame();
      assert(played.at(-1) === "g1f3", "move not played"); assert(!shapes().includes("e2e4green"), "drawing survived the move");
    });
    await check("selection shows legal dots, capture rings and a selected square", async () => {
      await mount("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1");
      await tap("e4");
      assert(document.querySelectorAll(".legal-dot").length === 1, "expected one quiet target dot");
      assert(document.querySelectorAll(".legal-capture").length === 1, "expected one capture ring");
      assert(document.querySelector('[data-square="e4"] .selected-square'), "selected square not highlighted");
    });
    await check("dragging shows a ghost at the origin, the piece under the pointer and the hovered target", async () => {
      await mount(START_FEN);
      const a = point("e2"), b = point("e4");
      pointer(a.group, "pointerdown", a); await frame();
      pointer(b.group, "pointermove", b); await frame();
      assert(document.querySelector(".drag-piece"), "dragged piece missing");
      assert(document.querySelector(".piece-ghost"), "origin ghost missing");
      assert(document.querySelector('[data-square="e4"] .drag-over'), "hovered target not highlighted");
      pointer(b.group, "pointerup", b); pointer(b.group, "click", b); await pending; await frame();
      assert(played[0] === "e2e4", "drop did not play e2e4");
      assert(!document.querySelector(".drag-piece") && !document.querySelector(".piece-ghost"), "drag visuals left behind");
      assert(!document.querySelector('[data-slide="e2e4"]'), "a dropped piece must not slide back in");
    });
    await check("click moves slide the piece; reduced motion and the preference turn it off", async () => {
      await mount(START_FEN);
      await tap("g1"); await tap("f3"); await pending; await frame();
      assert(document.querySelector('[data-slide="g1f3"]'), "no slide for g1f3");
      const slide = document.querySelector<SVGGElement>('[data-slide="g1f3"]')!;
      assert(getComputedStyle(slide).animationName === "piece-slide", "slide animation not applied");
      window.matchMedia = ((query: string) => ({ matches: query.includes("reduce"), media: query, addEventListener() {}, removeEventListener() {} })) as unknown as typeof window.matchMedia;
      await mount(START_FEN); await tap("g1"); await tap("f3"); await pending; await frame();
      assert(!document.querySelector("[data-slide]"), "slid despite reduced motion");
      window.matchMedia = originalMatch; prefs({ animation: false });
      await mount(START_FEN); await tap("g1"); await tap("f3"); await pending; await frame();
      assert(!document.querySelector("[data-slide]"), "slid with animation turned off");
    });
    await check("promotion picker sits on the board; Escape cancels and a click picks the knight", async () => {
      await mount("4k3/P7/8/8/8/8/8/4K3 w - - 0 1");
      await tap("a7"); await tap("a8");
      await until(() => document.querySelector(".board-shell .promotion-picker"), "picker not inside the board shell");
      assert(!document.querySelector("dialog[open]"), "a modal dialog opened instead of the board picker");
      const queen = document.querySelector<HTMLButtonElement>('[aria-label="Promote to queen"]')!, board = document.querySelector(".chessboard")!.getBoundingClientRect();
      assert(document.activeElement === queen, "queen is not focused first");
      assert(Math.abs(queen.getBoundingClientRect().top - board.top) < 2 && Math.abs(queen.getBoundingClientRect().left - board.left) < 2, "queen is not on a8");
      queen.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true })); await frame();
      assert(!document.querySelector(".promotion-picker") && played.length === 0, "Escape did not cancel");
      await tap("a7"); await tap("a8"); await until(() => document.querySelector(".promotion-picker"), "picker did not reopen");
      document.querySelector<HTMLButtonElement>('[aria-label="Promote to knight"]')!.click(); await frame(); await pending;
      assert(played[0] === "a7a8n", `expected a7a8n, got ${played}`);
    });
    await check("coordinates: inside, outside (square board kept) and off", async () => {
      await mount(START_FEN);
      assert(document.querySelectorAll("text.coordinate").length === 16, "inside coordinates missing");
      prefs({ coordinates: "outside" }); await frame();
      assert(document.querySelectorAll("text.coordinate").length === 0 && document.querySelectorAll(".coords-outer span").length === 16, "outside coordinates wrong");
      const shell = document.querySelector(".board-shell")!.getBoundingClientRect(), svg = document.querySelector(".chessboard")!.getBoundingClientRect();
      assert(Math.abs(shell.width - svg.width) < 1 && Math.abs(shell.height - svg.height) < 1 && Math.abs(svg.width - svg.height) < 1, "board shell is no longer the square board");
      prefs({ coordinates: "off" }); await frame();
      assert(!document.querySelector("text.coordinate") && !document.querySelector(".coords-outer"), "coordinates still shown");
    });
    await check("board themes recolour squares and piece size shrinks pieces", async () => {
      await mount(START_FEN);
      const light = () => getComputedStyle(document.querySelector(".square-light")!).fill;
      const before = light(); prefs({ theme: "wood" }); await frame();
      assert(light() !== before, "theme did not change the square colour");
      prefs({ pieceSize: "small" }); await frame();
      assert(document.querySelector('[data-square="e1"]') && document.querySelector('image[width="80"]'), "small pieces not rendered");
    });
    await check("engine best-move arrow follows the preference; check glow shows on the king", async () => {
      await mount(START_FEN); bestMove = { from: "e2", to: "e4" }; draw(); await frame();
      assert(shapes().includes("e2e4best"), "best-move arrow missing");
      prefs({ bestMoveArrow: false }); await frame();
      assert(!shapes().includes("e2e4best"), "best-move arrow not toggled off");
      await mount("4k3/8/8/8/8/8/8/4K2R w K - 0 1"); await tap("h1"); await tap("h8"); await pending; await frame();
      assert(document.querySelector('[data-square="e8"] .check-square'), "check highlight missing");
    });
    await check("sounds are off by default and synthesised when enabled", async () => {
      const tones: number[] = [];
      const param = () => ({ setValueAtTime() {}, exponentialRampToValueAtTime() {} });
      setAudioFactory(() => ({ currentTime: 0, destination: {} as AudioDestinationNode, state: "running", resume: async () => {},
        createGain: () => ({ gain: param(), connect() {} }) as unknown as GainNode,
        createOscillator: () => ({ type: "sine", frequency: param(), connect() {}, start() { tones.push(1); }, stop() {} }) as unknown as OscillatorNode }));
      await mount(START_FEN); await tap("g1"); await tap("f3"); await pending; await frame();
      assert(tones.length === 0, "a sound played while sounds were off");
      prefs({ sounds: true });
      await mount("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1"); await tap("e4"); await tap("d5"); await pending; await frame();
      assert(Number(tones.length) === 2, `capture should synthesise two tones, got ${tones.length}`);
      setAudioFactory(null);
    });
    await check("shortcuts: Home/End and Space, which leaves focused buttons alone", async () => {
      await mount(START_FEN); shortcutHits = [];
      for (const key of ["Home", "End", " "]) document.body.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }));
      const button = document.getElementById("focus-button")!; button.focus();
      button.dispatchEvent(new KeyboardEvent("keydown", { key: " ", bubbles: true, cancelable: true }));
      assert(shortcutHits.join() === "start,end,playBest", `unexpected shortcut hits: ${shortcutHits}`);
    });
  } finally { Element.prototype.setPointerCapture = capture; window.matchMedia = originalMatch; }
  const passed = cases.filter(c => c.passed).length; document.getElementById("result")!.textContent = `Board checks ${passed === cases.length ? "passed" : "failed"}: ${passed}/${cases.length}`;
  await fetch("/test/result", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ passed, total: cases.length, cases }) });
}
void run().catch(error => { document.getElementById("result")!.textContent = `Board checks failed: ${String(error)}`; });
