import { createRoot } from "react-dom/client";
import { flushSync } from "react-dom";
import { NarrationPanel } from "../../web/components/NarrationPanel";
import { useSettingsStore } from "../../web/state/settings";
import type { Claim, Level } from "../../shared/types";
import { START_FEN } from "../../shared/constants";
import "../../web/styles/tokens.css";
import "../../web/styles/layout.css";
const root = createRoot(document.getElementById("fixture")!);
const originalFetch = window.fetch.bind(window), checks: string[] = [];
let warning = false;
const text = `${"W".repeat(600)} ${"Compare the supplied verified ideas before choosing your move. ".repeat(30)}`;
const claims: Claim[] = [1, 2, 3].map(id => ({ id: `c${id}`, type: "principle", params: { text }, at: "root", status: "principle", text, squares: [], arrows: [] }));
window.fetch = Object.assign(async (...[input, init]: Parameters<typeof fetch>) => {
  if (init?.method === "POST" && String(input).endsWith("/explain")) {
    const body = JSON.parse(String(init.body));
    if (body.level !== useSettingsStore.getState().settings.defaultLevel) throw new Error("Request lost the shared level");
    const events = [
      ...(warning ? [{ event: "status", data: { state: "template", message: `Insufficient available RAM: 100 bytes via vm_stat; need 130 bytes. Choose a smaller installed model in Settings and restart. ${text}` } }] : []),
      { event: "claims", data: { claims } }, { event: "done", data: { mode: warning ? "template" : "model", text } },
    ];
    return new Response(events.map(e => `event: ${e.event}\ndata: ${JSON.stringify(e.data)}\n\n`).join(""), { headers: { "Content-Type": "text/event-stream" } });
  }
  return originalFetch(input, init);
}, { preconnect: window.fetch.preconnect });
const frame = () => new Promise(resolve => setTimeout(resolve, 25));
async function until(check: () => boolean) { const end = Date.now() + 3000; while (!check()) { if (Date.now() > end) throw new Error("Timed out waiting for compact narration"); await frame(); } }
function assert(value: unknown, message: string): asserts value { if (!value) throw new Error(message); }
function bounds(name: string) {
  const panel = document.querySelector<HTMLElement>(".narration-compact")!;
  assert(innerWidth === 1024 && innerHeight === 600, "Wrong test viewport");
  assert(panel.getBoundingClientRect().height <= 240.5, `${name}: taller than 240px`);
  assert(panel.scrollHeight <= panel.clientHeight + 1 && panel.scrollWidth <= panel.clientWidth + 1, `${name}: content overflow`);
  for (const node of [panel, ...panel.querySelectorAll<HTMLElement>("*")]) {
    if (!node.getClientRects().length) continue;
    const css = getComputedStyle(node);
    assert(![css.overflowX, css.overflowY].some(value => value === "auto" || value === "scroll"), `${name}: scroll container`);
    if (node.matches("p,button")) {
      const rect = node.getBoundingClientRect(), outer = panel.getBoundingClientRect();
      assert(rect.top >= outer.top && rect.bottom <= outer.bottom && rect.left >= outer.left && rect.right <= outer.right, `${name}: child outside panel`);
    }
  }
  const select = panel.querySelector('select[aria-label="Explanation level"]')!.getBoundingClientRect(), badge = panel.querySelector(".count")!.getBoundingClientRect();
  assert(Math.abs(select.top - badge.top) < 15, `${name}: level and source not on one line`);
  checks.push(name);
}
function view(value: string) { const select = document.querySelector<HTMLSelectElement>('select[aria-label="Explanation view"]')!; select.value = value; select.dispatchEvent(new Event("change", { bubbles: true })); }
async function run() {
  try {
    await useSettingsStore.getState().load();
    for (const level of ["beginner", "intermediate", "advanced"] as Level[]) for (const context of ["review", "socratic", "deck"]) {
      warning = false;
      useSettingsStore.setState(state => ({ settings: { ...state.settings, defaultLevel: level } }));
      const props = context === "review" ? { review: { id: "fixture", ply: 1 } } : context === "socratic" ? { socratic: { handleId: "fixture" } } : { played: { fen: START_FEN, move: "e2e4" } };
      flushSync(() => root.render(<NarrationPanel key={`${level}:${context}`} compact fen={START_FEN} disabled={false} onHighlight={() => {}} {...props} />));
      await frame();
      if (context !== "socratic") document.querySelector<HTMLButtonElement>("[data-explain-action]")!.click();
      await until(() => !!document.querySelector('[aria-label="Source: model"]'));
      bounds(`${level} ${context} summary`);
      document.querySelector<HTMLButtonElement>('[aria-label="Explanation pages"] button:last-child')!.click(); await frame(); bounds(`${level} ${context} next text`);
      view("claims"); await frame(); bounds(`${level} ${context} claims`);
      document.querySelector<HTMLButtonElement>('[aria-label="Claim pages"] button:last-child')!.click(); await frame(); bounds(`${level} ${context} next claim`);
      if (context === "deck") { view("actions"); await frame(); bounds(`${level} secondary actions`); }
      warning = true; document.querySelector<HTMLButtonElement>("[data-explain-action]")!.click();
      await until(() => !!document.querySelector('[aria-label="Source: template"]'));
      bounds(`${level} ${context} memory diagnostics`);
    }
    const message = `Compact checks passed: ${checks.length}/${checks.length} at 1024×600 (300×240 panel)`;
    parent.postMessage({ kind: "compact-result", message }, location.origin);
    await originalFetch("/test/result", { method: "POST", body: JSON.stringify({ message, checks }) });
  } catch (error) {
    const message = `Compact checks FAILED: ${String(error)}`; parent.postMessage({ kind: "compact-result", message }, location.origin);
    await originalFetch("/test/result", { method: "POST", body: JSON.stringify({ message, checks }) });
  }
}
void run();
