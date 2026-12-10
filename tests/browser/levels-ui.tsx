import { createRoot } from "react-dom/client";
import { App } from "../../web/App";
import "../../web/styles/tokens.css";
import "../../web/styles/layout.css";
import "../../web/styles/board.css";
createRoot(document.getElementById("root")!).render(<App />);
const key = "narration-level-checks";
const checks: string[] = JSON.parse(sessionStorage.getItem(key) ?? "[]");
const pause = () => new Promise(resolve => setTimeout(resolve, 25));
async function until(check: () => boolean, message: string) { const end = Date.now() + 10000; while (!check()) { if (Date.now() > end) throw new Error(message); await pause(); } }
function levels() { return [...document.querySelectorAll<HTMLSelectElement>('select[aria-label="Explanation level"]')]; }
function button(text: string) { const found = [...document.querySelectorAll<HTMLButtonElement>("button")].find(b => b.textContent === text || b.getAttribute("aria-label") === text); if (!found) throw new Error(`Missing ${text}`); found.click(); }
function select(selector: string, value: string) { const element = document.querySelector<HTMLSelectElement>(selector)!; if (!element) throw new Error(`Missing ${selector}`); element.value = value; element.dispatchEvent(new Event("change", { bubbles: true })); }
async function levelHere(name: string) { await until(() => levels().length > 0 && levels().every(s => s.value === "advanced" && !s.disabled), `${name}: level reset`); checks.push(name); }
async function page(hash: string, heading: string) { location.hash = hash; await until(() => document.querySelector("main h1")?.textContent === heading, `Missing page ${heading}`); }
async function run() {
  try {
    if (!checks.length) {
      await until(() => levels().some(s => !s.disabled), "Settings not loaded");
      select('select[aria-label="Explanation level"]', "advanced"); await levelHere("Analyze selection saved");
      const saved = await (await fetch("/api/settings")).json(); if (saved.defaultLevel !== "advanced") throw new Error("Selection not persisted by API");
      const square = (name: string) => document.querySelector(`[data-square="${name}"]`)!.dispatchEvent(new MouseEvent("click", { bubbles: true }));
      square("e2"); await until(() => document.querySelector('[data-square="e2"]')?.getAttribute("aria-pressed") === "true", "Piece not selected"); square("e4");
      await until(() => !!document.querySelector('[aria-label="e4 white pawn"]'), "Position did not change"); await levelHere("Changed position");
      button("Explain this position"); await until(() => !!document.querySelector('[aria-label="Position explanation"] .narration-text'), "Missing Analyze narration");
      await page("/settings", "Settings."); await until(() => document.querySelector<HTMLSelectElement>(".settings-form select")?.value === "advanced", "Settings level reset"); checks.push("Settings navigation");
      await page("/analyze", "Explore a position."); await levelHere("Analyze remount");
      await until(() => !!document.querySelector('[aria-label="Human comparison explanation"]'), "Missing Maia narration"); await levelHere("Maia narration"); button("Explain human comparison");
      await until(() => !!document.querySelector('[aria-label="Human comparison explanation"] .narration-text'), "Missing Maia explanation");
      await page("/socratic", "Find your move."); await levelHere("Guess navigation"); button("Start round");
      await until(() => !!document.querySelector("#socratic-move"), "Missing round"); button("Hint 1: Theme · cap 90");
      await until(() => document.querySelector('[aria-label="Hints"]')?.textContent?.includes("Assess piece activity and prophylaxis.") ?? false, "Hint did not use advanced style"); checks.push("Advanced hint");
      select("#socratic-move", "a2a3"); await pause(); button("Confirm a3"); await levelHere("Guess reveal");
      await until(() => !!document.querySelector('[aria-label="Position explanation"] .narration-text'), "Missing reveal narration");
      const context = await (await fetch("/test/context")).json(); location.hash = `/review/${context.reviewId}`;
      await until(() => [...document.querySelectorAll("button")].some(b => b.getAttribute("aria-label") === "Explain this move"), "Missing review page");
      await until(() => levels().length > 0, "Review narration not ready"); await levelHere("Review explain"); button("Next ply");
      await until(() => ![...document.querySelectorAll<HTMLButtonElement>("button")].find(b => b.getAttribute("aria-label") === "Explain this move")?.disabled, "Review ply not selected"); button("Explain this move");
      await until(() => !!document.querySelector('[aria-label="Position explanation"] .narration-text'), "Missing review narration");
      await page("/train", "Your blunder deck."); await levelHere("Deck navigation");
      await until(() => !!document.querySelector('#deck-move option[value="a2a3"]'), "Missing due card"); select("#deck-move", "a2a3"); await pause(); button("Grade answer");
      await until(() => !!document.querySelector('[aria-label="Position explanation"]'), "Missing deck reveal"); await levelHere("Deck reveal"); button("Explain this position");
      await until(() => !!document.querySelector('[aria-label="Position explanation"] .narration-text'), "Missing deck narration");
      const requests: { level: string }[] = await (await fetch("/test/requests")).json();
      if (requests.length < 6 || requests.some(r => r.level !== "advanced")) throw new Error(`Wrong request levels: ${JSON.stringify(requests)}`); checks.push("Narration and hint request levels");
      sessionStorage.setItem(key, JSON.stringify(checks)); location.reload(); return;
    }
    await levelHere("Full reload");
    const result = { passed: checks.length, checks }; document.getElementById("level-result")!.textContent = `Level checks passed: ${checks.length}/${checks.length}`;
    document.getElementById("level-cases")!.replaceChildren(...checks.map(name => { const row = document.createElement("li"); row.textContent = `PASS: ${name}`; return row; }));
    await fetch("/test/result", { method: "POST", body: JSON.stringify(result) });
  } catch (error) { document.getElementById("level-result")!.textContent = `Level checks FAILED: ${String(error)}`; await fetch("/test/result", { method: "POST", body: JSON.stringify({ checks, error: String(error) }) }); }
}
void run();
