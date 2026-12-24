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
      await page("/socratic", "Find your move."); await until(() => levels().some(s => !s.disabled), "Settings not loaded");
      select('select[aria-label="Explanation level"]', "advanced"); await levelHere("Guess selection saved");
      const saved = await (await fetch("/api/settings")).json(); if (saved.defaultLevel !== "advanced") throw new Error("Selection not persisted by API");
      await page("/settings", "Settings."); await until(() => document.querySelector<HTMLSelectElement>(".settings-form select")?.value === "advanced", "Settings level reset"); checks.push("Settings navigation");
      await page("/socratic", "Find your move."); await levelHere("Guess navigation"); button("Start round");
      await until(() => !!document.querySelector("#socratic-move"), "Missing round"); button("Hint 1: Theme · cap 90");
      await until(() => document.querySelector('[aria-label="Hints"]')?.textContent?.includes("Assess piece activity and prophylaxis.") ?? false, "Hint did not use advanced style"); checks.push("Advanced hint");
      const requests: { level: string }[] = await (await fetch("/test/requests")).json();
      if (!requests.length || requests.some(r => r.level !== "advanced")) throw new Error(`Wrong request levels: ${JSON.stringify(requests)}`); checks.push("Hint request levels");
      sessionStorage.setItem(key, JSON.stringify(checks)); location.reload(); return;
    }
    await levelHere("Full reload");
    const result = { passed: checks.length, checks }; document.getElementById("level-result")!.textContent = `Level checks passed: ${checks.length}/${checks.length}`;
    document.getElementById("level-cases")!.replaceChildren(...checks.map(name => { const row = document.createElement("li"); row.textContent = `PASS: ${name}`; return row; }));
    await fetch("/test/result", { method: "POST", body: JSON.stringify(result) });
  } catch (error) { document.getElementById("level-result")!.textContent = `Level checks FAILED: ${String(error)}`; await fetch("/test/result", { method: "POST", body: JSON.stringify({ checks, error: String(error) }) }); }
}
void run();
