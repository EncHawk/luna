import { createRoot } from "react-dom/client";
import { App } from "../../web/App";
import { useStore } from "../../web/state/store";
import { useReviewStore } from "../../web/state/review";
import { useExploreStore } from "../../web/state/explore";
import "../../web/styles/tokens.css";
import "../../web/styles/layout.css";
import "../../web/styles/board.css";
import "../../web/styles/frame.css";

interface Context { reviewId: string; plies: { ply: number; san: string; uci: string; placement: string }[] }
const pause = (ms = 25) => new Promise(resolve => setTimeout(resolve, ms));
async function until(check: () => unknown, message: string) { const end = Date.now() + 8000; while (!check()) { if (Date.now() > end) throw new Error(message); await pause(); } }
function assert(value: unknown, message: string): asserts value { if (!value) throw new Error(message); }
const $ = <T extends Element>(selector: string) => document.querySelector<T>(selector);
const $$ = <T extends Element>(selector: string) => [...document.querySelectorAll<T>(selector)];
const key = (name: string, target: EventTarget = document.body) => target.dispatchEvent(new KeyboardEvent("keydown", { key: name, bubbles: true, cancelable: true }));
/** A real keydown goes to the focused element (or the body), never to a fixed target. */
const press = (name: string) => key(name, document.activeElement ?? document.body);
/** Mouse press, release and click on a board square, with the focus change a browser would make on mousedown. */
function clickSquare(square: string) {
  const g = $<SVGGElement>(`[data-square="${square}"]`)!, at = { bubbles: true, cancelable: true, button: 0, pointerId: 3, pointerType: "mouse", clientX: g.getBoundingClientRect().left + 5, clientY: g.getBoundingClientRect().top + 5 };
  g.dispatchEvent(new PointerEvent("pointerdown", at));
  const down = new MouseEvent("mousedown", at); g.dispatchEvent(down); if (!down.defaultPrevented) g.focus();
  g.dispatchEvent(new PointerEvent("pointerup", at)); g.dispatchEvent(new MouseEvent("mouseup", at)); g.dispatchEvent(new MouseEvent("click", at));
}
const current = () => $(".move-table-scroll [aria-current='step']");
const cell = (san: string, side = false) => $$<HTMLButtonElement>(side ? ".move-table .variation-move" : ".move-table .move-cell").find(b => (b.textContent ?? "").replace(/^\d+\.+/, "").startsWith(san));
const button = (text: string) => $$<HTMLButtonElement>("button").find(b => b.textContent?.trim() === text);
function setText(field: HTMLTextAreaElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")!.set!.call(field, value);
  field.dispatchEvent(new Event("input", { bubbles: true }));
}
/** Play by keyboard on the board squares (Enter on source, then target). */
async function play(from: string, to: string) {
  await until(() => $(".chessboard")?.getAttribute("aria-busy") === "false", "board not interactive");
  for (const square of [from, to]) { const g = $<SVGGElement>(`[data-square="${square}"]`)!; g.focus(); key("Enter", g); await pause(40); }
  await until(() => $(".chessboard")?.getAttribute("aria-busy") === "false", `move ${from}${to} did not finish`);
}
const names: Record<string, string> = { pawn: "p", knight: "n", bishop: "b", rook: "r", queen: "q", king: "k" };
function boardPlacement() {
  const ranks: string[] = [];
  for (let rank = 8; rank >= 1; rank--) {
    let row = "", empty = 0;
    for (const file of "abcdefgh") {
      const [, color, piece] = ($(`[data-square="${file}${rank}"]`)?.getAttribute("aria-label") ?? "").split(" ");
      if (!piece) { empty++; continue; }
      if (empty) { row += empty; empty = 0; }
      row += color === "white" ? names[piece]!.toUpperCase() : names[piece]!;
    }
    ranks.push(row + (empty || ""));
  }
  return ranks.join("/");
}

async function run() {
  const context: Context = await (await fetch("/test/context")).json();
  window.location.hash = "#/analyze";
  createRoot(document.getElementById("root")!).render(<App />);
  const cases: { name: string; passed: boolean; error?: string }[] = [];
  const check = async (name: string, work: () => Promise<void>) => {
    try { await work(); cases.push({ name, passed: true }); } catch (error) { cases.push({ name, passed: false, error: ` — ${String(error)}` }); }
    const row = document.createElement("li"); row.textContent = `${cases.at(-1)!.passed ? "PASS" : "FAIL"}: ${name}${cases.at(-1)!.error ?? ""}`; $("#tree-cases")!.append(row);
  };
  await until(() => $(".chessboard") && useStore.getState().view, "Analyze board did not load");

  await check("Analyze: playing from an earlier ply adds an inline side line instead of truncating", async () => {
    await play("e2", "e4"); await play("e7", "e5"); await play("g1", "f3");
    await until(() => useStore.getState().history.length === 3, "main line not played");
    cell("e4")!.click(); await until(() => useStore.getState().cursor === 1 && !useStore.getState().loading, "could not select e4");
    await play("c7", "c5");
    await until(() => useStore.getState().line.join() === "e2e4,c7c5", "side line not active");
    const line = $(".move-table .variation-line");
    assert(line && /\(\s*1\.\.\.\s*c5\s*\)/.test(line.textContent ?? ""), `side line not shown inline: ${line?.textContent}`);
    assert(current()?.classList.contains("variation-move"), "side-line move is not current");
    assert(cell("Nf3"), "main line was truncated");
  });
  await check("Analyze: arrows step exactly one ply across the branch point", async () => {
    key("ArrowLeft"); await until(() => useStore.getState().cursor === 1 && !useStore.getState().loading, "ArrowLeft did not go back one ply");
    assert(current()?.textContent?.startsWith("e4"), `expected e4 current, got ${current()?.textContent}`);
    key("ArrowRight"); await until(() => useStore.getState().cursor === 2 && !useStore.getState().loading, "ArrowRight did not step one ply");
    assert(current()?.classList.contains("variation-move") && /c5/.test(current()!.textContent ?? ""), "did not return into the side line");
  });
  await check("Analyze: arrows keep stepping after clicking a square, the nav buttons, a move cell and a panel tab, and with a square focused by keyboard", async () => {
    const at = (cursor: number) => until(() => useStore.getState().cursor === cursor && !useStore.getState().loading, `cursor did not reach ${cursor} (at ${useStore.getState().cursor})`);
    clickSquare("a5"); await pause(40);
    assert(!document.activeElement?.closest(".chessboard"), `a clicked square kept focus: ${document.activeElement?.outerHTML.slice(0, 60)}`);
    assert(!$(".chessboard :focus-visible"), "a clicked square shows a focus ring");
    press("ArrowLeft"); await at(1); press("ArrowRight"); await at(2);
    press("ArrowUp"); await at(0); press("ArrowDown"); await at(2);
    $<HTMLButtonElement>('[aria-label="Previous move"]')!.focus(); $<HTMLButtonElement>('[aria-label="Previous move"]')!.click(); await at(1);
    press("ArrowRight"); await at(2);
    cell("e4")!.focus(); cell("e4")!.click(); await at(1); press("ArrowRight"); await at(2); press("ArrowLeft"); await at(1);
    $<HTMLButtonElement>("#under-fen-tab")!.focus(); $<HTMLButtonElement>("#under-fen-tab")!.click(); press("ArrowRight"); await at(2);
    // Keyboard move entry: Tab-focusing a square never captures the arrows.
    const g = $<SVGGElement>('[data-square="g1"]')!; g.focus(); assert(document.activeElement === g, "squares are not focusable");
    press("ArrowLeft"); await at(1); press("ArrowRight"); await at(2);
  });
  await check("Analyze: arrows do nothing while typing in a field and while a dialog is open", async () => {
    const field = $<HTMLTextAreaElement>("#move-comment")!; field.focus(); const before = useStore.getState().cursor;
    assert(key("ArrowLeft", field), "ArrowLeft in a text field was cancelled (caret movement blocked)");
    await pause(80); assert(useStore.getState().cursor === before, "arrow in a text field stepped the ply"); field.blur();
    const dialog = document.createElement("dialog"); dialog.append(document.createElement("button")); document.body.append(dialog); dialog.showModal();
    press("ArrowLeft"); await pause(80); assert(useStore.getState().cursor === before, "arrow stepped the ply behind a modal dialog");
    dialog.close(); dialog.remove(); press("ArrowLeft"); await until(() => useStore.getState().cursor === before - 1 && !useStore.getState().loading, "arrows did not resume after the dialog closed");
    press("ArrowRight"); await until(() => useStore.getState().cursor === before && !useStore.getState().loading, "ArrowRight did not return");
    // Leave the side line c5 selected, as the later annotation cases expect.
    cell("c5", true)!.click(); await until(() => useStore.getState().line.join() === "e2e4,c7c5" && useStore.getState().cursor === 2 && !useStore.getState().loading, "side line c5 not reselected");
  });
  await check("Analyze: opening name from the optional local openings file shows in the top strip", async () => {
    await until(() => /Sicilian Defense/.test($(".frame-strip .opening-name")?.textContent ?? ""), "opening name missing");
  });
  await check("Analyze: a NAG and a comment appear in the move table", async () => {
    $<HTMLButtonElement>("#under-fen-tab")!.click();
    await until(() => $('[aria-label="Good move"]'), "annotation controls missing");
    $<HTMLButtonElement>('[aria-label="Good move"]')!.click();
    await until(() => /c5!/.test(current()?.textContent ?? ""), "NAG glyph not shown");
    const comment = $<HTMLTextAreaElement>("#move-comment")!; setText(comment, "Sicilian"); await pause(); key("Enter", comment);
    await until(() => $$(".move-table .move-note").some(n => n.textContent === "Sicilian"), "comment not shown");
  });
  await check("Analyze: PGN export round-trips through Load PGN", async () => {
    const pgn = useStore.getState().exportPgn();
    assert(pgn.includes("(1... c5 $1 { Sicilian })"), `export missing side line/NAG/comment: ${pgn}`);
    setText($<HTMLTextAreaElement>("#pgn-tree-input")!, pgn); await pause();
    button("Load PGN")!.click();
    await until(() => /PGN loaded/.test($(".pgn-tools [role='status']")?.textContent ?? ""), "PGN did not load");
    assert(useStore.getState().exportPgn() === pgn, "re-exported PGN differs");
    assert(useStore.getState().cursor === 0 && $(".move-table .variation-line") && $$(".move-note").some(n => n.textContent === "Sicilian"), "loaded tree not rendered");
  });

  const reviewUrl = `/api/reviews/${encodeURIComponent(context.reviewId)}`;
  let stored = "", inStore = "";
  await check("Review: a board move opens an ephemeral side line", async () => {
    window.location.hash = `#/review/${encodeURIComponent(context.reviewId)}`;
    await until(() => useReviewStore.getState().review?.status === "done" && cell("e5"), "review did not load");
    cell("e5")!.click(); await until(() => useReviewStore.getState().selectedPly === 2, "could not select e5");
    stored = await (await fetch(reviewUrl)).text(); inStore = JSON.stringify(useReviewStore.getState().review);
    await play("f1", "c4");
    await until(() => useExploreStore.getState().active && /Exploring a side line/.test($(".explore-note")?.textContent ?? ""), "side line not started");
    assert(current()?.classList.contains("side-line") && /Bc4/.test(current()!.textContent ?? ""), "side-line move not current in the table");
    assert(/no stored review/.test($(".review-result")?.textContent ?? ""), "side-line result text missing");
  });
  await check("Review: arrows cross from the side line onto the reviewed move and back", async () => {
    key("ArrowLeft"); await until(() => useExploreStore.getState().cursor === 2 && useReviewStore.getState().selectedPly === 2, "did not step back onto e5");
    await until(() => /mistake/i.test($(".review-result")?.textContent ?? ""), "reviewed move result not shown");
    key("ArrowRight"); await until(() => useExploreStore.getState().cursor === 3 && /Bc4/.test(current()?.textContent ?? ""), "did not step back into the side line");
  });
  await check("Review: arrows still step after clicking a square and the Previous button", async () => {
    const at = (ply: number) => until(() => !useExploreStore.getState().active ? useReviewStore.getState().selectedPly === ply : useExploreStore.getState().cursor === ply, `ply did not reach ${ply}`);
    const start = useExploreStore.getState().cursor; clickSquare("a5"); await pause(40);
    assert(!document.activeElement?.closest(".chessboard"), "a clicked square kept focus on the board");
    press("ArrowLeft"); await at(start - 1); press("ArrowRight"); await at(start);
    $<HTMLButtonElement>('[aria-label="Previous move"]')!.click(); await at(start - 1); press("ArrowRight"); await at(start);
  });
  await check("Review: Back to game discards the side line; the stored review is unchanged", async () => {
    button("Back to game")!.click();
    await until(() => !useExploreStore.getState().active && !$(".explore-note") && !$(".move-table .variation-line"), "side line not discarded");
    await until(() => boardPlacement() === context.plies[1]!.placement && /e5/.test(current()?.textContent ?? ""), "board did not return to the reviewed move");
    assert(await (await fetch(reviewUrl)).text() === stored, "stored review changed on the server");
    assert(JSON.stringify(useReviewStore.getState().review) === inStore, "review store changed");
  });
  const passed = cases.filter(c => c.passed).length;
  $("#tree-result")!.textContent = `Tree checks ${passed === cases.length ? "passed" : "failed"}: ${passed}/${cases.length}`;
  await fetch("/test/result", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ passed, total: cases.length, cases }) });
}
void run().catch(error => { $("#tree-result")!.textContent = `Tree checks failed: ${String(error)}`; });
