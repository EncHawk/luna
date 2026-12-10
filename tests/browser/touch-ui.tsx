import { createRoot } from "react-dom/client";
import { flushSync } from "react-dom";
import { Board } from "../../web/components/board/Board";
import { START_FEN } from "../../shared/constants";
import type { Color, PositionView } from "../../shared/types";
import "../../web/styles/tokens.css";
import "../../web/styles/board.css";
const root = createRoot(document.getElementById("board")!);
let view: PositionView, orientation: Color = "w", generation = 0, pending: Promise<void> | null = null, played: string[] = [];
const frame = () => new Promise<void>(resolve => setTimeout(resolve, 25));
async function api(fen: string, moves?: string[]): Promise<PositionView> {
  const response = await fetch("/api/position", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ fen, ...(moves ? { moves } : {}) }) });
  if (!response.ok) throw new Error("Position request failed"); return response.json();
}
function draw() {
  flushSync(() => root.render(<Board key={generation} board={view.board} turn={view.turn} orientation={orientation} legalMoves={view.legalMoves} interactive onMove={uci => {
    played.push(uci); pending = api(view.fen, [uci]).then(next => { view = next; draw(); });
  }} />));
}
async function mount(fen: string, side: Color) { generation++; orientation = side; view = await api(fen); played = []; pending = null; draw(); await frame(); }
function point(square: string) {
  const group = document.querySelector<SVGGElement>(`[data-square="${square}"]`)!;
  const rect = group.querySelector("rect")!.getBoundingClientRect(); return { group, x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 };
}
function pointer(target: Element, type: string, at: ReturnType<typeof point>) {
  target.dispatchEvent(new PointerEvent(type, { bubbles: true, composed: true, pointerType: "touch", pointerId: 77, isPrimary: true, button: 0, buttons: type === "pointerdown" ? 1 : 0, clientX: at.x, clientY: at.y }));
}
async function tap(square: string) { const p = point(square); pointer(p.group, "pointerdown", p); pointer(p.group, "pointerup", p); pointer(p.group, "click", p); await frame(); }
async function drag(from: string, to: string) {
  const source = point(from), target = point(to); pointer(source.group, "pointerdown", source); pointer(target.group, "pointermove", target); pointer(target.group, "pointerup", target); pointer(target.group, "click", target); await frame();
}
function assert(value: unknown, message: string): asserts value { if (!value) throw new Error(message); }
async function run() {
  // Synthetic pointer IDs are not registered in the browser's native capture tracker.
  const capture = Element.prototype.setPointerCapture; Element.prototype.setPointerCapture = () => {};
  const cases: { name: string; passed: boolean; error?: string }[] = [];
  const check = async (name: string, work: () => Promise<void>) => {
    try { await work(); cases.push({ name, passed: true }); } catch (error) { cases.push({ name, passed: false, error: String(error) }); }
    const row = document.createElement("li"); row.textContent = `${cases.at(-1)!.passed ? "PASS" : "FAIL"}: ${name}${cases.at(-1)!.error ?? ""}`; document.getElementById("cases")!.append(row);
  };
  try {
    for (const side of ["w", "b"] as const) for (const method of ["tap", "drag"] as const) await check(`touch ${method} e2–e4, ${side} orientation`, async () => {
      await mount(START_FEN, side); if (method === "tap") { await tap("e2"); await tap("e4"); } else await drag("e2", "e4");
      await pending; assert(played.length === 1 && played[0] === "e2e4", "Expected exactly one e2e4 move"); assert(view.turn === "b", "Move was not applied by backend");
    });
    for (const method of ["tap", "drag"] as const) await check(`touch ${method} promotion waits for a knight choice`, async () => {
      await mount("4k3/P7/8/8/8/8/8/4K3 w - - 0 1", "w"); if (method === "tap") { await tap("a7"); await tap("a8"); } else await drag("a7", "a8");
      assert(played.length === 0, "Promotion was played before selection");
      const deadline = performance.now() + 2000; while (!document.querySelector(".promotion-picker") && performance.now() < deadline) await frame();
      const knight = document.querySelector<HTMLButtonElement>('[aria-label="Promote to knight"]'); assert(knight, "On-board promotion picker missing");
      const rect = knight.getBoundingClientRect(); pointer(knight, "click", { group: knight as unknown as SVGGElement, x: rect.left + rect.width / 2, y: rect.top + rect.height / 2 });
      await frame(); await pending; assert(Number(played.length) === 1 && played[0] === "a7a8n", "Expected knight underpromotion"); assert(view.pieces.some(p => p.sq === "a8" && p.type === "n"), "Backend did not apply promotion");
    });
    await check("cancelled touch drag never plays a move", async () => { await mount(START_FEN, "w"); const from = point("e2"), to = point("e4"); pointer(from.group, "pointerdown", from); pointer(from.group, "pointercancel", from); pointer(to.group, "pointerup", to); await frame(); assert(played.length === 0, "Cancelled drag played a move"); });
  } finally { Element.prototype.setPointerCapture = capture; }
  const passed = cases.filter(c => c.passed).length; document.getElementById("result")!.textContent = `Touch checks ${passed === cases.length ? "passed" : "failed"}: ${passed}/${cases.length}`;
  await fetch("/test/result", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ passed, total: cases.length, cases }) });
}
void run().catch(error => { document.getElementById("result")!.textContent = `Touch checks failed: ${String(error)}`; });
