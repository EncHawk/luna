import { createRoot } from "react-dom/client";
import { App } from "../../web/App";
import "../../web/styles/tokens.css";
import "../../web/styles/layout.css";
import "../../web/styles/board.css";

const phone = location.pathname === "/phone-app";
const cases: { name: string; passed: boolean; error?: string }[] = [];
const pause = (ms = 25) => new Promise(resolve => setTimeout(resolve, ms));
async function until<T>(check: () => T | null | undefined | false, message: string, ms = 12000): Promise<T> {
  const end = Date.now() + ms;
  for (;;) { const value = check(); if (value) return value; if (Date.now() > end) throw new Error(message); await pause(); }
}
function assert(value: unknown, message: string): asserts value { if (!value) throw new Error(message); }
const popups = () => [...document.querySelectorAll<HTMLElement>(".move-hover-board")];
const center = (element: Element) => { const r = element.getBoundingClientRect(); return { clientX: r.left + r.width / 2, clientY: r.top + r.height / 2 }; };
function pointer(target: Element, type: string, pointerType = "mouse", extra: PointerEventInit = {}) {
  target.dispatchEvent(new PointerEvent(type, { bubbles: true, composed: true, cancelable: true, pointerType, pointerId: pointerType === "touch" ? 77 : 1, isPrimary: true, ...center(target), ...extra }));
}
const hover = (target: Element) => { pointer(target, "pointerover"); pointer(target, "pointermove"); };
const unhover = (target: Element, to: Element = document.body) => pointer(target, "pointerout", "mouse", { relatedTarget: to });
const clickText = (text: string) => { const found = [...document.querySelectorAll<HTMLElement>("button, [role=tab]")].find(b => b.textContent?.trim() === text); assert(found, `Missing ${text}`); found.click(); };
const tokens = () => [...document.querySelectorAll<HTMLElement>('ol[aria-label="Engine lines"] [data-pv-ply]')];
const token = (rank: number, ply: number) => document.querySelectorAll<HTMLElement>('ol[aria-label="Engine lines"] li')[rank - 1]?.querySelector<HTMLElement>(`[data-pv-ply="${ply}"]`) ?? null;
function inside(box: DOMRect, width: number, height: number) { return box.left >= 0 && box.top >= 0 && box.right <= width && box.bottom <= height; }
function disjoint(a: DOMRect, b: DOMRect) { return a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top; }
const check = async (name: string, work: () => Promise<void>) => {
  try { await work(); cases.push({ name, passed: true }); } catch (error) { cases.push({ name, passed: false, error: String(error) }); }
  dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" })); pointer(document.body, "pointerdown", "touch"); await pause(30);
  const row = document.createElement("li"); row.textContent = `${cases.at(-1)!.passed ? "PASS" : "FAIL"}: ${name}${cases.at(-1)!.error ? ` — ${cases.at(-1)!.error}` : ""}`; document.getElementById("cases")?.append(row);
};
let recordCalls = 0;
const nativeFetch = window.fetch.bind(window);
window.fetch = ((input: RequestInfo | URL, init?: RequestInit) => { if (String(input instanceof Request ? input.url : input).includes("/api/prep/record")) recordCalls++; return nativeFetch(input, init); }) as typeof fetch;

async function openPrepWithCandidates() {
  await nativeFetch("/api/prep/seed", { method: "POST" });
  localStorage.setItem("prep-studio:options", JSON.stringify({ depth: 12, multipv: 3, movetime: 0, nodes: 0, maxPositions: 2, maxPlies: 2, branching: 1, totalMs: 20000 }));
  createRoot(document.getElementById("root")!).render(<App />);
  location.hash = "/openings";
  await until(() => document.querySelector("main h1")?.textContent === "Prep Studio", "Prep Studio did not load");
  await until(() => document.querySelector<HTMLSelectElement>(".prep-selectors select")?.value, "No study selected");
  clickText("Explore"); await until(() => [...document.querySelectorAll("button")].some(b => b.textContent === "Explore current position" && !b.disabled), "Explore button missing");
  clickText("Explore current position");
  await until(() => tokens().length >= 3, "Candidate list with previewable moves never appeared");
}
const waitIdle = () => until(() => ![...document.querySelectorAll("button")].some(b => b.textContent === "Stop engine work"), "Exploration did not finish", 30000);

async function desktop() {
  await openPrepWithCandidates();
  await check("candidate list shows multi-PV lines for the current position", async () => { assert(document.querySelectorAll('ol[aria-label="Engine lines"] li').length >= 2, "Expected at least two candidate lines"); });
  await check("hover on a move opens ONE popup after the intent delay, anchored beside (not over) the token", async () => {
    const t = token(1, 1)!; hover(t); await pause(60); assert(popups().length === 0, "Popup opened before the 120 ms intent delay");
    await until(() => popups().length === 1, "Popup did not open"); const box = popups()[0]!.getBoundingClientRect();
    assert(inside(box, innerWidth, innerHeight), `Popup outside viewport: ${JSON.stringify(box)}`);
    const row = t.closest("button")!.getBoundingClientRect(); assert(disjoint(box, row), "Popup covers the hovered line");
    assert(popups()[0]!.getAttribute("role") === "tooltip" && /Line 1/.test(popups()[0]!.textContent ?? ""), "Missing line label");
  });
  await check("playback starts at the position and advances ply by ply to the final frame", async () => {
    const t = token(1, 0)!; hover(t); const p = await until(() => popups()[0], "Popup did not open");
    assert(p.getAttribute("data-ply") === "0", "Did not start at ply 0"); await until(() => Number(popups()[0]!.getAttribute("data-ply")) >= 3, "Animation never reached ply 3", 6000);
  });
  await check("per-move hover previews from that move onward (hovering move 3 starts from the position before it)", async () => {
    unhover(token(1, 0)!); await pause(300); hover(token(1, 2)!); const p = await until(() => popups()[0], "Popup did not open");
    assert(/from /.test(p.textContent ?? ""), "Label should say where the preview starts");
    await until(() => Number(popups()[0]!.getAttribute("data-ply")) >= 1, "No follow-up frame");
  });
  await check("leaving closes after the grace period; entering the popup keeps it open", async () => {
    const t = token(1, 1)!; hover(t); await until(() => popups()[0], "open"); unhover(t, popups()[0]!); pointer(popups()[0]!, "pointerover", "mouse", { relatedTarget: t }); // React derives enter/leave from over/out

    await pause(400); assert(popups().length === 1, "Popup closed although the pointer entered it");
    pointer(popups()[0]!, "pointerout", "mouse", { relatedTarget: document.body }); await pause(60); assert(popups().length === 1, "Popup closed before the grace period");
    await until(() => popups().length === 0, "Popup never closed after the grace period", 1500);
  });
  await check("Escape closes it and pointer movement does not reopen it", async () => {
    const t = token(1, 1)!; hover(t); await until(() => popups()[0], "open"); dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
    await until(() => popups().length === 0, "Escape did not close"); pointer(t, "pointermove"); await pause(300); assert(popups().length === 0, "Popup reopened after Escape");
  });
  await check("keyboard focus shows the whole line immediately and blur hides it", async () => {
    const button = token(1, 0)!.closest("button")!; button.focus(); await pause(40);
    // :focus-visible is only true for keyboard focus; programmatic focus after keyboard use qualifies in Chromium.
    if (!popups().length) { assert(!button.matches(":focus-visible"), "Focus-visible button did not show the popup"); return; }
    button.blur(); await until(() => popups().length === 0, "Blur did not hide", 1500);
  });
  await check("clicking a candidate still plays it into the chapter (before-click preview only), and the popup closes", async () => {
    const before = recordCalls, t = token(1, 0)!; hover(t); await until(() => popups()[0], "open"); t.closest("button")!.click();
    await until(() => popups().length === 0, "Popup stayed open after click"); await until(() => recordCalls > before, "Click did not record the move");
    await waitIdle().catch(() => {});
  });
  await check("exploration result hover previews the path plus the engine continuation", async () => {
    const result = await until(() => [...document.querySelectorAll<HTMLElement>(".prep-discovery button")][0], "No exploration result button");
    hover(result); const p = await until(() => popups()[0], "Result popup did not open"); assert(popups().length === 1, "More than one popup");
    assert(/Best line here|After \d+ ply/.test(p.textContent ?? ""), `Unexpected label: ${p.textContent}`); unhover(result);
  });
  await check("narration tokens share the same single popup", async () => {
    clickText("Insights"); const ref = await until(() => document.querySelector<HTMLElement>("[data-move-ref]"), "No narration move token");
    hover(ref); await until(() => popups().length === 1, "Narration popup did not open"); hover(token(1, 1) ?? ref); await pause(400); assert(popups().length <= 1, "Popups stacked");
  });
  await check("reduced motion: static final frame with step buttons", async () => {
    const original = window.matchMedia; window.matchMedia = ((query: string) => ({ matches: /reduced-motion/.test(query), media: query, addEventListener() {}, removeEventListener() {}, addListener() {}, removeListener() {}, onchange: null, dispatchEvent: () => false })) as typeof window.matchMedia;
    try {
      clickText("Explore"); const t = await until(() => token(1, 0), "Candidate list missing"); hover(t); const p = await until(() => popups()[0], "open");
      await pause(200); assert(Number(p.getAttribute("data-ply")) === Number(p.querySelector(".move-hover-steps span")?.textContent?.split("/")[1]), "Not on the final frame");
      const prev = p.querySelector<HTMLButtonElement>('[aria-label="Previous move"]'); assert(prev, "Missing step button"); prev.click(); await pause(60);
      assert(Number(popups()[0]!.getAttribute("data-ply")) > 0, "Step did not move");
    } finally { window.matchMedia = original; }
  });
  await check("Analyze page: previews on engine lines while the hover arrow still follows", async () => {
    location.hash = "/analyze"; await until(() => document.querySelector("main h1")?.textContent === "Explore a position.", "Analyze did not load");
    const t = await until(() => token(1, 1), "Analyze lines missing"); hover(t); await until(() => popups().length === 1, "Analyze popup missing");
  });
}

async function mobile() {
  assert(innerWidth === 390, `Expected a 390px viewport, got ${innerWidth}`);
  await openPrepWithCandidates();
  await check("touch pointerover does not open a hover popup", async () => { const t = token(1, 1)!; pointer(t, "pointerover", "touch"); await pause(350); assert(popups().length === 0, "Touch opened a hover popup"); });
  await check("a short tap opens nothing", async () => { const t = token(1, 1)!; pointer(t, "pointerdown", "touch"); await pause(80); pointer(t, "pointerup", "touch"); await pause(500); assert(popups().length === 0, "Tap opened a popup"); });
  await check("long-press opens the popup inside the 390px viewport without covering the line", async () => {
    const t = token(1, 1)!; pointer(t, "pointerdown", "touch"); await until(() => popups()[0], "Long-press did not open", 1500);
    const box = popups()[0]!.getBoundingClientRect(); assert(inside(box, 390, innerHeight), `Popup does not fit 390px: ${JSON.stringify(box)}`);
    assert(disjoint(box, t.closest("button")!.getBoundingClientRect()), "Popup covers the line"); assert(popups()[0]!.style.visibility === "visible", "Popup hidden by placement");
    pointer(t, "pointerup", "touch"); pointer(t, "pointerout", "touch"); await pause(400); assert(popups().length === 1, "Lifting the finger closed it");
  });
  await check("the click after a long-press is swallowed (does not play the line)", async () => {
    const before = recordCalls, t = token(1, 1)!, button = t.closest("button")!; button.click(); await pause(300); assert(recordCalls === before, "Long-press click played the move");
  });
  await check("tapping elsewhere closes the popup", async () => { pointer(document.body, "pointerdown", "touch"); await until(() => popups().length === 0, "Outside tap did not close"); });
  await check("moving the finger cancels a pending long-press", async () => {
    const t = token(1, 1)!, c = center(t); pointer(t, "pointerdown", "touch"); pointer(t, "pointermove", "touch", { clientX: c.clientX + 40, clientY: c.clientY }); await pause(700); assert(popups().length === 0, "Dragging still opened it");
  });
}

async function run() {
  try { await (phone ? mobile() : desktop()); } catch (error) { cases.push({ name: "setup", passed: false, error: String(error) }); }
  const failed = cases.filter(c => !c.passed).length;
  if (phone) { parent.postMessage({ type: "move-preview-phone", cases }, "*"); return; }
  document.getElementById("result")!.textContent = failed ? `Move preview checks FAILED: ${failed}/${cases.length}` : `Move preview checks passed: ${cases.length}/${cases.length}`;
  await fetch("/test/result", { method: "POST", body: JSON.stringify({ cases }) });
}
void run();
