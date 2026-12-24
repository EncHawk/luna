import { expect, test } from "bun:test";
import { START_FEN } from "../../shared/constants";
import { addLine, deleteNode, nodeAt, treeToPgn, type MoveTree } from "../../shared/move-tree";
import type { Chapter, ExploredPosition } from "../../shared/prep";
import { parsePgnTree } from "../../server/chess/pgn-tree";
import { Position } from "../../server/chess/position";
import { loadTheory } from "../../server/prep/theory";
import { findSharedPositions, graftLine, graftTransposition, positionKey, sharedQueries } from "../../server/prep/transpositions";
import { divergencePoints, outlineOf, phaseOf, variationGroups, VARIATION_LIMITS } from "../../server/prep/variations";
import { numberedSan } from "../../web/components/prep/PrepSharing";

const theory = loadTheory(new URL("../../vendor/chess-openings/openings.tsv", import.meta.url).pathname);
const uci = (sans: string, from = START_FEN) => { let pos = Position.fromStrictFen(from); return sans.split(" ").map(san => { const move = pos.legalMoves().find(item => item.san === san); if (!move) throw new Error(`illegal ${san}`); pos = pos.play(move.uci); return move.uci; }); };
function chapter(id: string, title: string, lines: string[], extra: Partial<Chapter> = {}): Chapter {
  let tree: MoveTree = { children: [] };
  for (const line of lines) { let pos = Position.fromStrictFen(START_FEN); tree = addLine(tree, [], uci(line).map(move => { const info = pos.legalMoves().find(item => item.uci === move)!; pos = pos.play(move); return { uci: move, san: info.san, fen: pos.fen() }; })); }
  return { id, studyId: "study", title, revision: 1, repertoire: null, initialFen: START_FEN, headers: {}, children: tree.children, rootComment: "", rootShapes: [], ...extra };
}
const find = (chap: Chapter, others: Chapter[] = [], path: string[] = [], explored: ExploredPosition[] = [], pv: string[][] = []) =>
  findSharedPositions({ theory, chapter: chap, chapters: [chap, ...others], queries: sharedQueries(chap, path, explored, pv) });

test("position key ignores move counters and non-capturable en passant, keeps capturable en passant and castling rights", () => {
  expect(positionKey("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1")).toBe(positionKey("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 17 40"));
  expect(positionKey("rnbqkbnr/ppp1pppp/8/3pP3/8/8/PPPP1PPP/RNBQKBNR w KQkq d6 0 3")).not.toBe(positionKey("rnbqkbnr/ppp1pppp/8/3pP3/8/8/PPPP1PPP/RNBQKBNR w KQkq - 0 3"));
  expect(positionKey("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1")).not.toBe(positionKey("r3k2r/8/8/8/8/8/8/R3K2R w Kkq - 0 1"));
  // Different move orders reach one key.
  const a = Position.fromStrictFen(START_FEN).play("g1f3").play("g8f6").play("b1c3").play("b8c6"), b = Position.fromStrictFen(START_FEN).play("b1c3").play("b8c6").play("g1f3").play("g8f6");
  expect(positionKey(a.fen())).toBe(positionKey(b.fen()));
});

test("catalog transpositions: Amar Opening order vs Hungarian Opening order, and Colle/Pterodactyl vs Modern", () => {
  const amar = chapter("a", "Amar", ["Nh3 d5 g3 e5"]), result = find(amar);
  const hungarian = result.hits.find(hit => hit.other.name.startsWith("Hungarian Opening"))!;
  expect(hungarian).toBeDefined(); expect(hungarian.kind).toBe("other-opening"); expect(hungarian.found.where).toBe("endpoint");
  expect(hungarian.other.uci).toEqual(uci("g3 e5 Nh3 d5")); expect(hungarian.route.uci).toEqual(uci("Nh3 d5 g3 e5")); expect(hungarian.routeOpening).toContain("Amar Opening");
  expect(hungarian.preview.fenBefore).toBe(START_FEN); expect(hungarian.preview.line.slice(0, 4)).toEqual(uci("g3 e5 Nh3 d5"));
  expect(numberedSan(START_FEN, hungarian.other.san)).toBe("1.g3 e5 2.Nh3 d5");
  const modern = find(chapter("m", "Modern", ["d4 g6 Nf3 Bg7"])).hits.find(hit => hit.other.uci.join(" ") === uci("Nf3 g6 d4 Bg7").join(" "))!;
  expect(modern.kind).toBe("other-opening"); expect(modern.other.name).toContain("Modern Defense");
});

test("study-endpoint check lists catalog continuations the chapter does not cover yet", () => {
  const study = chapter("e", "Endpoint", ["d4 g6 Nf3 Bg7"]);
  const hit = find(study).hits.find(item => item.other.uci.join(" ") === uci("Nf3 g6 d4 Bg7").join(" "))!;
  expect(hit.found.where).toBe("endpoint"); expect(hit.uncovered.length).toBeGreaterThan(0); expect(hit.uncovered.map(move => move.san)).toContain("e4");
  // Once the study plays e4 there, it is no longer reported as uncovered.
  const covered = chapter("e2", "Endpoint+", ["d4 g6 Nf3 Bg7 e4"]);
  const after = find(covered, [], uci("d4 g6 Nf3 Bg7")).hits.find(item => item.other.uci.join(" ") === uci("Nf3 g6 d4 Bg7").join(" "))!;
  expect(after.found.where).toBe("current"); expect(after.uncovered.map(move => move.san)).not.toContain("e4"); expect(after.uncovered.map(move => move.san)).toContain("e3");
});

test("another chapter that reaches the position is linked as `covered`; off-catalog orders surface as other-chapter hits", () => {
  const mine = chapter("mine", "Mine", ["Nf3 g6 d4 Bg7"]), theirs = chapter("theirs", "Pterodactyl study", ["d4 g6 Nf3 Bg7 c4 c5"]);
  const hit = find(mine, [theirs]).hits.find(item => item.other.uci.join(" ") === uci("d4 g6 Nf3 Bg7").join(" "))!;
  // The catalog name wins the entry; the chapter with the same order only fills `covered` (no duplicate row).
  expect(hit.other.source).toBe("catalog"); expect(hit.covered).toMatchObject({ chapterId: "theirs", chapterTitle: "Pterodactyl study", path: uci("d4 g6 Nf3 Bg7 c4 c5").slice(0, 4) });
  expect(hit.uncovered.map(move => move.san)).toContain("c4"); expect(hit.preview.fenBefore).toBe(START_FEN); expect(hit.preview.line.slice(0, 4)).toEqual(uci("d4 g6 Nf3 Bg7"));
  const odd = find(chapter("o1", "Odd A", ["a3 a6 h3 h6 Nf3 Nf6"]), [chapter("o2", "Odd B", ["Nf3 Nf6 a3 a6 h3 h6 e3 e6"])]).hits.find(item => item.other.chapterId === "o2")!;
  expect(odd.kind).toBe("other-chapter"); expect(odd.other.source).toBe("chapter"); expect(odd.covered).toMatchObject({ chapterId: "o2", chapterTitle: "Odd B" }); expect(odd.uncovered.map(move => move.san)).toEqual(["e3"]);
  expect(odd.preview.line).toEqual([...uci("Nf3 Nf6 a3 a6 h3 h6"), uci("e3", Position.fromStrictFen(START_FEN).play("g1f3").play("g8f6").play("a2a3").play("a7a6").play("h2h3").play("h7h6").fen())[0]!]);
  // A same-titled chapter from the same start (the other repertoire colour) is a copy, not a transposition.
  expect(find(chapter("c1", "Copy", ["a3 a6 h3 h6 Nf3 Nf6"]), [chapter("c2", "Copy", ["Nf3 Nf6 a3 a6 h3 h6"])]).hits.some(item => item.other.chapterId === "c2")).toBe(false);
});

test("shared positions are also found along engine candidate lines and explored positions", () => {
  const study = chapter("s", "Study", ["Nh3 d5"]);
  const viaPv = find(study, [], uci("Nh3 d5"), [], [uci("g3 e5", study.children[0]!.children[0]!.fen)]);
  const hit = viaPv.hits.find(item => item.other.name.startsWith("Hungarian Opening"))!;
  expect(hit.found.where).toBe("engine-line"); expect(hit.found.label).toContain("engine line 1"); expect(hit.route.uci).toEqual(uci("Nh3 d5 g3 e5"));
  const analysis = { fen: "", depth: 10, multipv: 2, engine: "t", terminal: null, winner: null, score: null, lines: [], evidence: null } as ExploredPosition["analysis"];
  const explored = find(chapter("x", "X", ["Nh3 d5 g3 e5"]), [], [], [{ path: uci("Nh3 d5 g3 e5"), analysis, insights: [], narration: [] }]);
  expect(explored.hits.some(item => item.found.where === "endpoint" || item.found.where === "explored")).toBe(true);
  expect(explored.hits.filter(item => item.other.name.startsWith("Hungarian Opening"))).toHaveLength(1); // deduped across queries
});

test("the same move order is never reported as a transposition of itself", () => {
  const study = chapter("same", "Same", ["g3 e5 Nh3 d5"]);
  expect(find(study).hits.every(hit => hit.other.uci.join(" ") !== uci("g3 e5 Nh3 d5").join(" "))).toBe(true);
});

test("graft adds the alternative order and uncovered continuations as tagged variations, leaves existing nodes alone, and is undone by deleting the branch", () => {
  const study = chapter("g", "Graft", ["d4 g6 Nf3 Bg7"]), hit = find(study).hits.find(item => item.other.uci.join(" ") === uci("Nf3 g6 d4 Bg7").join(" "))!;
  const next = graftTransposition(study, { mode: "both", route: hit.route.uci, alt: { fenBefore: hit.other.initialFen, uci: hit.other.uci }, continuations: [hit.uncovered[0]!.uci] });
  const alt = nodeAt(next, hit.other.uci)!; expect(alt.prepStatus).toBe("transposition"); expect(nodeAt(next, [...hit.other.uci, hit.uncovered[0]!.uci])?.prepStatus).toBe("transposition");
  expect(nodeAt(next, hit.route.uci)?.prepStatus).toBeUndefined(); expect(nodeAt(next, uci("d4"))?.prepStatus).toBeUndefined();
  expect(nodeAt(next, [...hit.route.uci, hit.uncovered[0]!.uci])).not.toBeNull();
  expect(next.children.map(node => node.uci)).toEqual([uci("d4")[0]!, uci("Nf3")[0]!]); expect(study.children).toHaveLength(1);
  const undone = deleteNode({ children: next.children }, uci("Nf3"));
  const strip = (tree: { children: Chapter["children"] }): unknown => JSON.stringify(tree.children.map(node => node.uci));
  expect(strip(undone)).toBe(strip(study));
  // The graft is idempotent for what already exists and reports illegal/mismatched input instead of guessing.
  expect(() => graftTransposition(study, { mode: "order", route: hit.route.uci, alt: { fenBefore: hit.other.initialFen, uci: uci("Nf3 g6 d4 Bf8") }, continuations: [] })).toThrow();
  expect(() => graftTransposition(study, { mode: "continuations", route: hit.route.uci, continuations: [] })).toThrow("Nothing to add");
  expect(() => graftTransposition(study, { mode: "continuations", route: hit.route.uci, continuations: ["a1a8"] })).toThrow();
});

test("graftLine tags a whole branch and refuses illegal lines", () => {
  const study = chapter("l", "Line", ["d4 d5"]), line = uci("c4 e6 Nc3", study.children[0]!.children[0]!.fen);
  const next = graftLine(study, uci("d4 d5"), line, "theory");
  expect(nodeAt(next, uci("d4 d5 c4"))?.prepStatus).toBe("theory"); expect(nodeAt(next, uci("d4"))?.prepStatus).toBeUndefined();
  expect(() => graftLine(study, uci("d4 d5"), ["a1a8"], "engine")).toThrow();
});

test("phase detection from material", () => {
  expect(phaseOf(Position.fromStrictFen(START_FEN)).phase).toBe("opening");
  expect(phaseOf(Position.fromStrictFen("r1bq1rk1/pp2bppp/2n1pn2/2pp4/3P4/2PBPN2/PP1N1PPP/R1BQ1RK1 w - - 0 9")).phase).toBe("opening");
  expect(phaseOf(Position.fromStrictFen("r1bq1rk1/pp2bppp/2n1pn2/2pp4/3P4/2PBPN2/PP1N1PPP/R1BQ1RK1 w - - 0 15")).phase).toBe("middlegame");
  const noQueens = phaseOf(Position.fromStrictFen("r1b2rk1/pp2bppp/2n1pn2/2pp4/3P4/2PBPN2/PP1N1PPP/R1B2RK1 w - - 0 15"));
  expect(noQueens).toMatchObject({ phase: "middlegame", queensOff: true });
  expect(phaseOf(Position.fromStrictFen("2r3k1/pp3ppp/4p3/8/8/4P3/PP3PPP/2R3K1 w - - 0 30"))).toMatchObject({ phase: "endgame", queensOff: true });
  expect(phaseOf(Position.fromStrictFen("4k3/pp3ppp/8/8/8/8/PP3PPP/4K3 w - - 0 40")).phase).toBe("endgame");
});

test("outline names structures, material imbalance, and withholds material claims mid-exchange", () => {
  const iqp = outlineOf(Position.fromStrictFen("r1bq1rk1/pp2bppp/2n1pn2/8/3P4/2N1BN2/PP2BPPP/R2Q1RK1 w - - 0 12"));
  expect(iqp.labels.join()).toContain("isolated queen pawn (White)"); expect(iqp.summary).toContain("isolated queen pawn");
  const bishops = outlineOf(Position.fromStrictFen("4k3/8/8/8/8/8/PPPP4/2B1KB2 w - - 0 30"));
  expect(bishops.imbalance).toBe("White is 4 pawns up"); expect(bishops.features).toContain("White has the bishop pair");
  expect(outlineOf(Position.fromStrictFen("4k3/8/8/8/8/8/PPPP4/2B1KB2 w - - 0 30"), false).imbalance).toBeNull();
});

test("branches are grouped by divergence point, summarised, and unique features are those no sibling reaches", () => {
  const study = chapter("v", "QG", ["d4 d5 c4 e6 Nc3 Nf6 Bg5 Be7 e3 O-O Nf3 h6 Bh4 b6", "d4 d5 c4 c6 Nf3 Nf6 Nc3 dxc4 a4 Bf5"]);
  const result = variationGroups({ chapter: study, path: uci("d4 d5 c4"), theory, explored: [] });
  const first = result.groups[0]!;
  expect(first.after).toBe("after 1.d4 d5 2.c4"); expect(first.path).toEqual(uci("d4 d5 c4"));
  const e6 = first.branches.find(branch => branch.first.san === "e6")!, c6 = first.branches.find(branch => branch.first.san === "c6")!;
  expect(e6.source).toBe("study"); expect(e6.instead).toBeNull(); expect(c6.instead?.san).toBe("e6"); expect(c6.source).toBe("study");
  expect(first.branches.some(branch => branch.source === "book" && !["e6", "c6"].includes(branch.first.san))).toBe(true);
  expect(c6.unique).toContain("Black is 1 pawn up"); expect(e6.unique).not.toContain("Black is 1 pawn up");
  for (const branch of first.branches) { expect(branch.preview.fenBefore).toBe(first.fen); expect(branch.preview.line).toEqual(branch.line.uci); expect(branch.preview.maxPlies).toBe(16); expect(branch.preview.label).toContain(branch.end.phase[0]!.toUpperCase()); expect(branch.line.uci.length).toBeLessThanOrEqual(16); }
  expect(result.groups.reduce((sum, group) => sum + group.branches.length, 0)).toBeLessThanOrEqual(VARIATION_LIMITS.total);
  expect(divergencePoints({ chapter: study, path: uci("d4 d5 c4"), explored: [] }).length).toBeLessThanOrEqual(VARIATION_LIMITS.points);
});

test("engine alternatives from cached exploration become branches; branches ending on the same position are merged", () => {
  // 1.e4 e5 2.Nf3 Nc6 3.Bb5 / 3.Bc4 are siblings; the engine's second line transposes to the study's move order.
  const study = chapter("t", "Open", ["e4 e5 Nf3 Nc6 Bb5 a6", "e4 e5 Nf3 Nc6 Bc4 Bc5"]);
  const at = uci("e4 e5 Nf3 Nc6"), pos = at.reduce((p, move) => p.play(move), Position.fromStrictFen(START_FEN));
  const line = (rank: number, moves: string[], cp: number) => ({ rank, move: { uci: moves[0]!, san: "x" } as never, score: { cp, mate: null, winPct: 50 }, depth: 18, pvUci: moves, pvSan: moves });
  const analysis = { fen: pos.fen(), depth: 18, multipv: 3, engine: "t", terminal: null, winner: null, score: null, evidence: null,
    lines: [line(1, uci("Bb5 a6", pos.fen()), 30), line(2, uci("d4 exd4 Nxd4", pos.fen()), 20), line(3, uci("Bc4 Bc5", pos.fen()), 10)] } as unknown as ExploredPosition["analysis"];
  const result = variationGroups({ chapter: study, path: at, theory, explored: [{ path: at, analysis, insights: [], narration: [] }] });
  const group = result.groups[0]!, firsts = group.branches.map(branch => `${branch.source}:${branch.first.san}`);
  expect(firsts).toContain("study:Bb5"); expect(firsts).toContain("engine:d4");
  // Engine lines 1 and 3 end on exactly the study positions, so they fold into the study branches instead of repeating.
  expect(firsts).not.toContain("engine:Bb5"); expect(firsts).not.toContain("engine:Bc4");
  const bb5 = group.branches.find(branch => branch.first.san === "Bb5")!; expect(bb5.alsoVia).toEqual([{ source: "engine", san: "Bb5" }]);
  expect(group.branches.find(branch => branch.first.san === "d4")!.score).toMatchObject({ cp: 20 });
});

test("the transposition tag survives PGN export and import, and PGNs without it still parse", () => {
  const study = chapter("p", "Pgn", ["d4 g6 Nf3 Bg7"]), hit = find(study).hits.find(item => item.other.uci.join(" ") === uci("Nf3 g6 d4 Bg7").join(" "))!;
  const grafted = graftTransposition(study, { mode: "both", route: hit.route.uci, alt: { fenBefore: hit.other.initialFen, uci: hit.other.uci }, continuations: [hit.uncovered[0]!.uci] });
  const pgn = treeToPgn({ children: grafted.children }, grafted.initialFen);
  expect(pgn).toContain("[%prep transposition]");
  const parsed = parsePgnTree(pgn);
  expect(nodeAt({ children: parsed.children }, hit.other.uci)?.prepStatus).toBe("transposition");
  expect(nodeAt({ children: parsed.children }, uci("d4"))?.prepStatus).toBeUndefined();
  // The tag never leaks into comment text.
  expect(JSON.stringify(parsed.children)).not.toContain("[%prep");
  const legacy = parsePgnTree("1. e4 e5 {[%prep theory]} 2. Nf3 Nc6 *");
  expect(nodeAt({ children: legacy.children }, uci("e4 e5"))?.prepStatus).toBe("theory"); expect(legacy.children).toHaveLength(1);
  expect(parsePgnTree("1. d4 d5 2. c4 *").children[0]!.children[0]!.children[0]!.prepStatus).toBeUndefined();
});
