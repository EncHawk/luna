import { expect, test } from "bun:test";
import { openDatabase } from "../../server/db";
import { studiesRepository } from "../../server/db/repos/studies";
import { canonicalChapter, importChapters } from "../../server/prep/studies";
import { chapterInputSchema, pgnShapes, shapesPgn } from "../../shared/prep";
import { treeToPgn } from "../../shared/move-tree";
import { START_FEN } from "../../shared/constants";
import { prepRoutes } from "../../server/http/prep-routes";

const pgn = '[Event "Chapter A"]\n\n{ Root plan [%csl Re4] } 1. e4 $5 { Centre [%cal Ge2e4] } e5 (1... c5 $1 { Sicilian [%csl Yd5] }) 2. Nf3 *';
test("study PGN round-trips root/node comments, arrows/circles, NAGs, variations and colour", () => {
  const chapters = importChapters(pgn, "study", "w"), chapter = chapters[0]!;
  expect(chapter.rootComment).toBe("Root plan"); expect(chapter.rootShapes).toEqual([{ from: "e4", to: "e4", brush: "red" }]);
  expect(chapter.children[0]!.shapes).toEqual([{ from: "e2", to: "e4", brush: "green" }]);
  expect(chapter.children[0]!.children.map(n => n.san)).toEqual(["e5", "c5"]);
  const exported = treeToPgn(chapter, chapter.initialFen, { ChapterName: chapter.title, Repertoire: "w" });
  const again = importChapters(exported, "study")[0]!;
  expect(again.children).toEqual(chapter.children); expect(again.rootShapes).toEqual(chapter.rootShapes); expect(again.repertoire).toBe("w");
  expect(importChapters(exported + "\n" + exported, "study")).toHaveLength(2);
});
test("shape conventions are bounded and invalid squares/colours are ignored", () => {
  const shapes = pgnShapes("[%cal Ge2e4,Rd1d8,Ze8e9] [%csl Yd4,Bf5]");
  expect(shapes).toHaveLength(4); expect(pgnShapes(shapesPgn(shapes))).toEqual(shapes);
});
test("chapter canonicalization rejects illegal moves and recomputes forged SAN/FEN", () => {
  const chapter = importChapters(pgn, "study")[0]!; chapter.children[0]!.san = "FORGED"; chapter.children[0]!.fen = "bad";
  const valid = canonicalChapter(chapterInputSchema.parse(chapter)); expect(valid.children[0]!.san).toBe("e4");
  chapter.children[0]!.uci = "e2e5"; expect(() => canonicalChapter(chapterInputSchema.parse(chapter))).toThrow("Illegal");
});
test("SQLite studies persist chapters, reject stale revisions, reorder and cascade delete", () => {
  const db = openDatabase(":memory:");
  try {
    const repo = studiesRepository(db), study = repo.create("White prep");
    const a = repo.add(importChapters(pgn, study.id)[0]!), b = repo.add(canonicalChapter(chapterInputSchema.parse({ studyId: study.id, title: "Empty" })));
    const saved = repo.save(a.id, a.revision, { ...a, title: "Renamed", repertoire: "b" }); expect(saved.revision).toBe(1);
    expect(() => repo.save(a.id, 0, a)).toThrow("another editor"); expect(repo.chapter(a.id).title).toBe("Renamed");
    repo.reorder(study.id, [b.id, a.id]); expect(repo.chapters(study.id).map(c => c.id)).toEqual([b.id, a.id]);
    expect(() => repo.reorder(study.id, [a.id, a.id])).toThrow("exactly once");
    const empty = treeToPgn(b, START_FEN); expect(importChapters(empty, study.id)[0]!.children).toEqual([]);
    repo.remove(study.id); expect(repo.list()).toEqual([]); expect(() => repo.chapter(a.id)).toThrow("not found");
  } finally { db.close(); }
});
test("study HTTP routes import and export full chapters without engine work", async () => {
  const db = openDatabase(":memory:"), routes = prepRoutes(db, (_method, handler) => async req => handler(req));
  const request = (path: string, body?: unknown) => new Request(`http://local${path}`, body ? { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) } : {});
  try {
    const study = await (await routes["/api/prep/studies"](request("/api/prep/studies", { title: "Prep" }))).json();
    const chapters = await (await routes["/api/prep/import"](request("/api/prep/import", { studyId: study.id, pgn }))).json(); expect(chapters).toHaveLength(1);
    const response = await routes["/api/prep/export"](request(`/api/prep/export?studyId=${study.id}`)); expect(await response.text()).toContain("[%cal Ge2e4]");
    expect(await (await routes["/api/prep/studies/:id"](request(`/api/prep/studies/${study.id}`))).json()).toMatchObject({ study: { title: "Prep" }, chapters: [{ title: "Chapter A" }] });
  } finally { db.close(); }
});
