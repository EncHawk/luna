import { expect, test } from "bun:test";
import { readFileSync } from "node:fs";
import { parseOpeningLines } from "../../server/chess/openings";
import { curatedSeeds, CURATED_OPENINGS } from "../../server/prep/seeds";
import { Theory } from "../../server/prep/theory";
import { openDatabase } from "../../server/db";
import { prepRoutes } from "../../server/http/prep-routes";
import { studiesRepository } from "../../server/db/repos/studies";
import { START_FEN } from "../../shared/constants";
const source = new URL("../../vendor/chess-openings/openings.tsv", import.meta.url).pathname;
const lines = parseOpeningLines(readFileSync(source, "utf8"));
test("curated mainstream seed chapters exist for both colours and contain CC0 line trees", () => {
  for (const color of ["w", "b"] as const) {
    const seeds = curatedSeeds(lines, color); expect(seeds).toHaveLength(CURATED_OPENINGS.length);
    expect(seeds.every(item => item.chapter.repertoire === color && item.chapter.children.length > 0)).toBe(true);
    for (const label of ["Sicilian Najdorf", "Sicilian Dragon", "Sicilian Sveshnikov", "Sicilian Taimanov", "London", "Catalan", "Réti"]) expect(seeds.some(item => item.chapter.title === label)).toBe(true);
  }
});
test("theory index includes continuations, terminal names and clock-normalized positions", () => {
  const theory = new Theory(lines.slice(0, 2)); const root = theory.at(START_FEN);
  expect(root.known).toBe(true); expect(root.moves[0]!.san).toBe("Nh3");
  expect(theory.at(START_FEN.replace("0 1", "20 10"))).toEqual(root);
});
test("seeding is idempotent and never overwrites edited chapter annotations", async () => {
  const db = openDatabase(":memory:"), routes = prepRoutes(db, (_method, handler) => async req => handler(req), () => source);
  try {
    const run = async () => (await routes["/api/prep/seed"](new Request("http://local/api/prep/seed", { method: "POST" }))).json();
    const first = await run(); expect(first.map((r: { created: number }) => r.created)).toEqual([28, 28]);
    const repo = studiesRepository(db), chapter = repo.chapters("prep-seed-w")[0]!; repo.save(chapter.id, 0, { ...chapter, rootComment: "My own plan" });
    const second = await run(); expect(second.every((r: { created: number }) => r.created === 0)).toBe(true);
    expect(repo.chapter(chapter.id).rootComment).toBe("My own plan");
  } finally { db.close(); }
});
test("picking one opening card seeds only that chapter, three moves deep for each side", async () => {
  const db = openDatabase(":memory:"), routes = prepRoutes(db, (_method, handler) => async req => handler(req), () => source);
  try {
    const call = async (body?: unknown) => (await routes["/api/prep/starters"](new Request("http://local/api/prep/starters", body ? { method: "POST", body: JSON.stringify(body), headers: { "Content-Type": "application/json" } } : {}))).json();
    const cards = await call(); expect(cards).toHaveLength(CURATED_OPENINGS.length);
    expect(cards.every((card: { uci: string[]; board: string[] }) => card.uci.length === 6 && card.board.length === 8)).toBe(true);
    const made = await call({ label: "Sicilian Najdorf" }); await call({ label: "Sicilian Najdorf" });
    const repo = studiesRepository(db);
    expect(repo.list().map(study => study.id)).toEqual(["prep-seed-b"]);
    const chapters = repo.chapters("prep-seed-b"); expect(chapters.map(chapter => chapter.title)).toEqual(["Sicilian Najdorf"]);
    let nodes = chapters[0]!.children; for (const uci of made.uci) { expect(nodes[0]!.uci).toBe(uci); nodes = nodes[0]!.children; }
  } finally { db.close(); }
});
