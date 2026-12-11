import { expect, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { OpeningsPage } from "../../web/pages/OpeningsPage";
import { AnnotationEditor, ExploreFields, MemoryPosition } from "../../web/components/prep/PrepPanels";
import { TreeMoveTable } from "../../web/components/frame/TreeMoveTable";
import { moveListModel } from "../../web/state/tree";
import { chapterInputSchema, exploreOptionsSchema, findChapterPosition } from "../../shared/prep";
import { adoptPath, treeToPgn } from "../../shared/move-tree";
import { canonicalChapter, importChapters } from "../../server/prep/studies";
import { repertoireIndex } from "../../server/prep/explore";
import { START_FEN } from "../../shared/constants";
const chapter = { ...canonicalChapter(chapterInputSchema.parse({ studyId: "s", title: "C", repertoire: "w" })), id: "c", revision: 0 };
test("Prep Studio exposes one board, explicit actions, study management and accessible controls", () => {
  const html = renderToStaticMarkup(<OpeningsPage />);
  for (const label of ["Prep Studio", "Study", "Chapter", "Seed White + Black repertoires", "Create study", "Play SAN or UCI", "Explore current position", "Explore line endpoint", "Where it goes wrong", "Scan already-imported games", "Chapter move tree"]) expect(html).toContain(label);
  expect(html).toContain('href="#/openings" aria-current="page"'); expect(html).not.toContain('href="#/socratic"');
});
test("budget controls expose depth/node/time limits and keyboard shape annotation", () => {
  const options = renderToStaticMarkup(<ExploreFields value={exploreOptionsSchema.parse({})} onChange={() => {}} disabled={false} />);
  for (const label of ["Target depth", "Nodes per search", "Maximum explored positions", "Total action budget", "prefetch at most one"]) expect(options).toContain(label);
  const editor = renderToStaticMarkup(<AnnotationEditor chapter={chapter} comment="" nags={[]} shapes={[]} disabled={false} canAdopt={true} onComment={() => {}} onNag={() => {}} onShapes={() => {}} onTitle={() => {}} onRepertoire={() => {}} onAdopt={() => {}} />);
  for (const label of ["Shape origin", "Shape destination", "Shape colour", "Adopt selected line", 'aria-label="Brilliant move"', "Position comment"]) expect(editor).toContain(label);
});
test("practice status stays outside repertoire until adoption and survives annotated PGN", () => {
  const data = importChapters("1.e4 {[%prep practice]} e5 *", "s", "w")[0]!;
  expect(repertoireIndex([{ ...data, id: "c", revision: 0 }]).get(`w:${START_FEN.split(" ").slice(0, 4).join(" ")}`)!.has("e2e4")).toBe(false);
  const adopted = { ...data, children: adoptPath(data, ["e2e4"]).children };
  expect(adopted.children[0]!.prepStatus).toBe("repertoire");
  expect(importChapters(treeToPgn(adopted, data.initialFen), "s")[0]!.children[0]!.prepStatus).toBe("repertoire");
  expect(findChapterPosition(data, data.children[0]!.fen)).toEqual(["e2e4"]); expect(findChapterPosition(data, START_FEN)).toEqual([]);
});
test("tree moves announce number, side and SAN including a Black setup", () => {
  const data = importChapters('[SetUp "1"]\n[FEN "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1"]\n\n1... e5 *', "s")[0]!;
  const html = renderToStaticMarkup(<TreeMoveTable rows={moveListModel(data, [], data.initialFen)} atStart={true} onStart={() => {}} onSelect={() => {}} label="Moves" />); expect(html).toContain('aria-label="1. Black e5"');
});

test("memory move tokens are keyboard-focusable verified played refs", () => {
  const html = renderToStaticMarkup(<MemoryPosition item={{ fen: START_FEN, seenCount: 2, errorCount: 1, lastSeen: 1000, recentLoss: null, previousLoss: null, trend: "unknown", flags: ["repertoireDeviation"], observation: { id: "saved", chapterId: "c", fen: START_FEN, move: "g1f3", san: "Nf3", side: "w", source: "practice", sourceId: "saved", classification: null, loss: null, flags: ["repertoireDeviation"], book: false, repertoire: false, createdAt: 1000 } }} orientation="w" disabled={false} onOpen={() => {}} onAssess={() => {}} onReview={() => {}} />);
  expect(html).toContain('class="narration-move"'); expect(html).toContain('aria-label="1. White Nf3, played line"'); expect(html).toContain("Assess pending move");
});
