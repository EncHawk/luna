import { createRoot } from "react-dom/client";
import { App } from "../../web/App";
import "../../web/styles/tokens.css";
import "../../web/styles/layout.css";
import "../../web/styles/board.css";

interface Expected { ply: number; san: string; uci: string; cp: number; placement: string }
const checks: string[] = [];
const pause = (ms = 25) => new Promise(resolve => setTimeout(resolve, ms));
async function until(check: () => boolean, message: string) { const end = Date.now() + 8000; while (!check()) { if (Date.now() > end) throw new Error(message); await pause(); } }
function assert(value: unknown, message: string): asserts value { if (!value) throw new Error(message); }
const $ = <T extends Element>(selector: string) => document.querySelector<T>(selector);
const names: Record<string, string> = { pawn: "p", knight: "n", bishop: "b", rook: "r", queen: "q", king: "k" };
/** Rebuild FEN piece placement from the rendered board's square labels. */
function boardPlacement() {
  const ranks: string[] = [];
  for (let rank = 8; rank >= 1; rank--) {
    let row = "", empty = 0;
    for (const file of "abcdefgh") {
      const [, color, piece] = ($(`[data-square="${file}${rank}"]`)?.getAttribute("aria-label") ?? "").split(" ");
      if (!piece) { empty++; continue; }
      if (empty) { row += empty; empty = 0; }
      const letter = names[piece]!; row += color === "white" ? letter.toUpperCase() : letter;
    }
    ranks.push(row + (empty || ""));
  }
  return ranks.join("/");
}
const plot = () => $<HTMLDivElement>(".eval-graph-plot")!;
const selected = () => Number(plot().getAttribute("aria-valuenow"));
const evalBar = () => $(".board-evaluation .eval-bar")!;
const barLabel = (cp: number) => `${cp > 0 ? "+" : ""}${(cp / 100).toFixed(2)}`;
const tipEval = (cp: number) => cp === 0 ? "0.0" : `${cp > 0 ? "+" : "−"}${Math.abs(cp / 100).toFixed(1)}`;
function dotCenter(ply: number) { const r = $(`.eval-graph-dot[data-ply="${ply}"] .eval-graph-hit`)!.getBoundingClientRect(); return { clientX: r.left + r.width / 2, clientY: r.top + r.height / 2 }; }
function pointer(type: string, at: { clientX: number; clientY: number }, target: Element = plot()) {
  target.dispatchEvent(new PointerEvent(type, { bubbles: true, cancelable: true, pointerId: 7, pointerType: "mouse", button: 0, buttons: type === "pointerup" ? 0 : 1, ...at }));
}
function key(target: EventTarget, name: string) { target.dispatchEvent(new KeyboardEvent("keydown", { key: name, bubbles: true, cancelable: true })); }

async function expectPly(expected: Expected, name: string) {
  await until(() => selected() === expected.ply && boardPlacement() === expected.placement, `${name}: board did not reach ply ${expected.ply} (at ${selected()})`);
  const current = $<HTMLButtonElement>('.review-moves [aria-current="step"]');
  assert(current && current.textContent?.includes(expected.san), `${name}: move list highlights "${current?.textContent}" not ${expected.san}`);
  const list = $(".review-moves")!.getBoundingClientRect(), item = current.getBoundingClientRect();
  assert(item.top >= list.top - 1 && item.bottom <= list.bottom + 1, `${name}: highlighted move not scrolled into view`);
  await until(() => evalBar().getAttribute("aria-valuetext")?.endsWith(barLabel(expected.cp)) ?? false, `${name}: eval bar shows "${evalBar().getAttribute("aria-valuetext")}", want ${barLabel(expected.cp)}`);
  const last = [...document.querySelectorAll(".last-move")].map(r => r.closest("[data-square]")?.getAttribute("data-square")).sort();
  assert(last.join() === [expected.uci.slice(0, 2), expected.uci.slice(2, 4)].sort().join(), `${name}: last-move highlight on ${last.join()} not ${expected.uci}`);
  assert($(`.eval-graph-cursor[data-cursor-ply="${expected.ply}"]`) && $(`.eval-graph-dot.selected[data-ply="${expected.ply}"]`), `${name}: graph cursor/dot not at ${expected.ply}`);
  checks.push(name);
}

async function run() {
  const context: { reviewId: string; plies: Expected[] } = await (await fetch("/test/context")).json();
  const ply = (n: number) => context.plies[n - 1]!;
  createRoot(document.getElementById("root")!).render(<App />);
  location.hash = `#/review/${encodeURIComponent(context.reviewId)}`;
  await until(() => document.querySelectorAll(".review-moves li").length === context.plies.length && !!$(".board-evaluation .eval-bar") && !!$('[data-square="e2"]'), "Review did not load");
  assert(context.plies.length >= 80, "Fixture shorter than 80 plies");
  const overview = $<HTMLDetailsElement>("details.review-overview"); if (overview) overview.open = true;
  await until(() => document.querySelectorAll(".eval-graph-dot").length === context.plies.length && plot().getBoundingClientRect().width > 0, "Graph dots missing");
  const heading = $(".eval-graph-panel h2")?.textContent ?? "";
  assert(heading === "Evaluation for White" && !heading.includes("$"), `Bad heading "${heading}"`);
  assert(plot().scrollHeight <= plot().clientHeight + 1 && plot().scrollWidth <= plot().clientWidth + 1, "Graph scrolls");
  assert(document.querySelectorAll(".eval-graph-dot.marked").length > 20, "Error dots not marked"); checks.push(`Graph renders ${context.plies.length} ply dots without scrolling`);
  const startPlacement = boardPlacement(), startBar = evalBar().getAttribute("aria-valuetext");

  const target = ply(62), number = 31;
  pointer("pointermove", dotCenter(62));
  await until(() => !!$('[role="tooltip"]'), "Tooltip missing on hover");
  const tip = $('[role="tooltip"]')!.textContent ?? "";
  assert(tip.includes(`${number}... ${target.san}??`) && tip.includes("Blunder") && tip.endsWith(tipEval(target.cp)), `Tooltip text "${tip}"`);
  checks.push(`Hover tooltip: ${tip}`);

  pointer("pointerdown", dotCenter(62)); pointer("pointerup", dotCenter(62));
  await expectPly(target, "Click dot 62 moves board, move list and eval bar");
  assert(boardPlacement() !== startPlacement && evalBar().getAttribute("aria-valuetext") !== startBar, "Board or eval bar unchanged from start");

  plot().focus(); key(plot(), "ArrowRight"); await expectPly(ply(63), "Graph ArrowRight steps one ply"); await pause(150); assert(selected() === 63, "Graph ArrowRight double-stepped");
  plot().blur(); key(document.body, "ArrowLeft"); await expectPly(ply(62), "App ArrowLeft steps one ply"); await pause(150); assert(selected() === 62, "App ArrowLeft double-stepped");

  pointer("pointerdown", dotCenter(10)); pointer("pointermove", dotCenter(15)); pointer("pointermove", dotCenter(20)); pointer("pointerup", dotCenter(20));
  await expectPly(ply(20), "Drag snaps to ply 20");
  const between = { ...dotCenter(40), clientY: plot().getBoundingClientRect().top + 3 };
  between.clientX += 1; pointer("pointerdown", between); pointer("pointerup", between);
  await expectPly(ply(40), "Click on empty graph area snaps to nearest ply");

  const flipped = evalBar().classList.contains("flipped");
  $<HTMLButtonElement>("[data-flip-board]")!.click();
  await until(() => evalBar().classList.contains("flipped") !== flipped, "Eval bar did not flip with the board"); checks.push("Eval bar flips with the board");

  return `Eval graph checks passed: ${checks.length}/${checks.length} on a ${context.plies.length}-ply review`;
}
void run().catch(error => `Eval graph checks FAILED after ${checks.length}: ${error instanceof Error ? error.message : String(error)}`).then(async message => {
  $("#graph-result")!.textContent = message; $("#graph-cases")!.innerHTML = checks.map(c => `<li>${c.replace(/</g, "&lt;")}</li>`).join("");
  await fetch("/test/result", { method: "POST", body: JSON.stringify({ message, checks }) });
});
