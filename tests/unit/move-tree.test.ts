import { afterEach, expect, spyOn, test } from "bun:test";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { api } from "../../web/api/client";
import { useStore } from "../../web/state/store";
import { addLine, deleteNode, EMPTY_TREE, isMainline, lineEntries, mainContinuation, moveListModel, nodeAt, promoteNode, setComment, toggleNag, treeToPgn, type MoveTree, type Row, type Token } from "../../web/state/tree";
import { Position } from "../../server/chess/position";
import { parsePgnTree } from "../../server/chess/pgn-tree";
import { deepestOpening, openingTable, parseOpenings } from "../../server/chess/openings";
import { opening, openingsPath, pgnTree } from "../../server/http/handlers/pgn-tree";
import { START_FEN } from "../../shared/constants";
import type { HistoryEntry } from "../../shared/types";

const mocks: { mockRestore(): void }[] = [], dirs: string[] = [];
afterEach(() => { for (const m of mocks.splice(0)) m.mockRestore(); for (const d of dirs.splice(0)) rmSync(d, { recursive: true, force: true }); });
/** History entries for a uci line from a FEN, computed by the server Position wrapper. */
function entries(ucis: string[], fen = START_FEN): HistoryEntry[] {
  let pos = Position.fromStrictFen(fen);
  return ucis.map(uci => { const san = pos.legalMoves().find(m => m.uci === uci)!.san; pos = pos.play(uci); return { uci, san, fen: pos.fen() }; });
}
function backend() {
  mocks.push(spyOn(api, "position").mockImplementation(async ({ fen, moves }) => {
    const history = entries(moves ?? [], fen);
    return { ...Position.fromStrictFen(history.at(-1)?.fen ?? fen).view(), history };
  }), spyOn(api, "opening").mockResolvedValue({ opening: null, available: false }));
}
// 1. e4 e5 (1... c5 2. Nf3) 2. Nf3 (2. Bc4) Nc6
function sample(): MoveTree {
  let tree = addLine(EMPTY_TREE, [], entries(["e2e4", "e7e5", "g1f3", "b8c6"]));
  tree = addLine(tree, ["e2e4"], entries(["c7c5", "g1f3"], entries(["e2e4"])[0]!.fen));
  return addLine(tree, ["e2e4", "e7e5"], entries(["f1c4"], entries(["e2e4", "e7e5"])[1]!.fen));
}

test("node ids are deterministic uci paths and new moves become side lines", () => {
  const tree = sample();
  expect(nodeAt(tree, ["e2e4", "c7c5", "g1f3"])?.id).toBe("e2e4.c7c5.g1f3");
  expect(tree.children[0]!.children.map(n => n.san)).toEqual(["e5", "c5"]);
  expect(mainContinuation(tree, [])).toEqual(["e2e4", "e7e5", "g1f3", "b8c6"]);
  expect(isMainline(tree, ["e2e4", "e7e5", "f1c4"])).toBe(false);
  expect(addLine(tree, ["e2e4"], entries(["c7c5"], entries(["e2e4"])[0]!.fen))).toEqual(tree);
  expect(sample()).toEqual(tree);
  expect(lineEntries(tree, ["e2e4", "c7c5", "g1f3"]).map(e => e.san)).toEqual(["e4", "c5", "Nf3"]);
});

test("comments, exclusive move-quality NAGs, delete and promote", () => {
  let tree = setComment(sample(), ["e2e4"], "  Best by test ");
  expect(nodeAt(tree, ["e2e4"])?.comment).toBe("Best by test");
  expect(nodeAt(setComment(tree, ["e2e4"], " "), ["e2e4"])).not.toHaveProperty("comment");
  tree = toggleNag(tree, ["e2e4"], 1); tree = toggleNag(tree, ["e2e4"], 3);
  expect(nodeAt(tree, ["e2e4"])?.nags).toEqual([3]);
  tree = toggleNag(tree, ["e2e4"], 14);
  expect(nodeAt(tree, ["e2e4"])?.nags).toEqual([3, 14]);
  expect(nodeAt(toggleNag(toggleNag(tree, ["e2e4"], 3), ["e2e4"], 14), ["e2e4"])).not.toHaveProperty("nags");
  const promoted = promoteNode(tree, ["e2e4", "c7c5", "g1f3"]);
  expect(mainContinuation(promoted, [])).toEqual(["e2e4", "c7c5", "g1f3"]);
  expect(nodeAt(promoted, ["e2e4", "c7c5"])?.id).toBe("e2e4.c7c5");
  expect(deleteNode(tree, ["e2e4", "c7c5"]).children[0]!.children.map(n => n.san)).toEqual(["e5"]);
});

test("store: playing from an earlier ply creates a variation instead of truncating", async () => {
  backend(); const s = useStore.getState(); await s.reset();
  for (const uci of ["e2e4", "e7e5", "g1f3"]) await useStore.getState().playMove(uci);
  await useStore.getState().goTo(1);
  await useStore.getState().playMove("c7c5");
  let state = useStore.getState();
  expect(state.history.map(m => m.san)).toEqual(["e4", "c5"]);
  expect(mainContinuation(state.tree, [])).toEqual(["e2e4", "e7e5", "g1f3"]);
  // Re-playing an existing move enters it instead of duplicating it, keeping its continuation.
  await useStore.getState().goTo(1); await useStore.getState().playMove("e7e5");
  state = useStore.getState();
  expect(state.tree.children[0]!.children).toHaveLength(2);
  expect(state.history.map(m => m.san)).toEqual(["e4", "e5", "Nf3"]);
  expect(state.cursor).toBe(2);
});

test("arrows step exactly one ply along the active line across a variation boundary", async () => {
  backend(); await useStore.getState().reset();
  for (const uci of ["e2e4", "e7e5", "g1f3", "b8c6"]) await useStore.getState().playMove(uci);
  await useStore.getState().goTo(2); await useStore.getState().playMove("f1c4"); await useStore.getState().playMove("g8f6");
  const step = async (delta: number) => { const s = useStore.getState(); await s.goTo(s.cursor + delta); return useStore.getState(); };
  let state = useStore.getState();
  expect(state.line).toEqual(["e2e4", "e7e5", "f1c4", "g8f6"]); expect(state.cursor).toBe(4);
  state = await step(-1); expect([state.cursor, state.history[state.cursor - 1]!.san]).toEqual([3, "Bc4"]);
  state = await step(-1); expect([state.cursor, state.history[state.cursor - 1]!.san]).toEqual([2, "e5"]);
  // Back across the branch point and forward again stays in the side line, one ply at a time.
  state = await step(1); expect([state.cursor, state.history[state.cursor - 1]!.san]).toEqual([3, "Bc4"]);
  expect(state.view?.fen).toBe(entries(["e2e4", "e7e5", "f1c4"]).at(-1)!.fen);
  await useStore.getState().goToNode(["e2e4", "e7e5", "g1f3"]);
  state = useStore.getState(); expect(state.line).toEqual(["e2e4", "e7e5", "g1f3", "b8c6"]); expect(state.cursor).toBe(3);
  state = await step(1); expect(state.history[state.cursor - 1]!.san).toBe("Nc6");
});

test("store: delete inside the current line returns to the parent; comments and NAGs survive navigation", async () => {
  backend(); await useStore.getState().reset();
  for (const uci of ["e2e4", "e7e5"]) await useStore.getState().playMove(uci);
  await useStore.getState().goTo(1); await useStore.getState().playMove("c7c5");
  useStore.getState().setComment(["e2e4", "c7c5"], "Sicilian"); useStore.getState().toggleNag(["e2e4", "c7c5"], 5);
  await useStore.getState().goTo(0); await useStore.getState().goToNode(["e2e4", "c7c5"]);
  expect(nodeAt(useStore.getState().tree, ["e2e4", "c7c5"])).toMatchObject({ comment: "Sicilian", nags: [5] });
  await useStore.getState().deleteVariation(["e2e4", "c7c5"]);
  const state = useStore.getState();
  expect(state.cursor).toBe(1); expect(state.line).toEqual(["e2e4", "e7e5"]); expect(nodeAt(state.tree, ["e2e4", "c7c5"])).toBeNull();
});

test("move list model: two-column main line, Lichess-style interruptions and inline side lines", () => {
  const tree = setComment(toggleNag(sample(), ["e2e4", "e7e5", "f1c4"], 6), ["e2e4", "e7e5"], "Classical");
  const rows = moveListModel(tree, ["e2e4", "e7e5", "f1c4"], START_FEN);
  const text = (row: Row) => row.kind === "moves" ? `${row.number}|${row.white?.san ?? "…"}|${row.black?.san ?? "…"}`
    : row.lines.map(line => line.map((t: Token) => t.kind === "move" ? `${t.label ? t.label + " " : ""}${t.cell.san}${t.cell.nags.join("")}` : t.kind === "comment" ? `{${t.text}}` : t.kind === "open" ? "(" : ")").join(" ")).join(" / ");
  // c5 is Black's alternative to e5: the comment on e5 and that side line interrupt the table before move 2.
  expect(rows.map(text)).toEqual(["1|e4|e5", "{Classical} / ( 1... c5 2. Nf3 )", "2|Nf3|…", "( 2. Bc4?! )", "2|…|Nc6"]);
  const bc4 = (rows[3] as Extract<Row, { kind: "variations" }>).lines[0]![1] as Extract<Token, { kind: "move" }>;
  expect(bc4.cell).toMatchObject({ path: ["e2e4", "e7e5", "f1c4"], current: true, onPath: true, ply: 3, nags: ["?!"] });
  const e5 = (rows[0] as Extract<Row, { kind: "moves" }>).black!;
  expect(e5).toMatchObject({ current: false, onPath: true, hasComment: true });
  // A Black-to-move start numbers its first move "N...".
  const fen = "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1", black = addLine(EMPTY_TREE, [], entries(["e7e5", "g1f3"], fen));
  expect(moveListModel(black, [], fen).map(text)).toEqual(["1|…|e5", "2|Nf3|…"]);
});

test("PGN export writes variations, comments and NAGs, and round-trips through the importer", () => {
  const tree = setComment(toggleNag(sample(), ["e2e4", "e7e5", "f1c4"], 6), ["e2e4", "e7e5"], "Classical {sic}");
  const pgn = treeToPgn(tree, START_FEN, { White: "Ann \"A\"", Result: "*" });
  expect(pgn).toContain('[White "Ann \\"A\\""]');
  expect(pgn.split("\n\n")[1]!.trim()).toBe("1. e4 e5 { Classical sic } (1... c5 2. Nf3) 2. Nf3 (2. Bc4 $6) 2... Nc6 *");
  const back = parsePgnTree(pgn);
  expect(back.initialFen).toBe(START_FEN);
  expect({ children: back.children }).toEqual({ children: setComment(tree, ["e2e4", "e7e5"], "Classical sic").children });
  expect(back.headers.White).toBe('Ann "A"');
  const fen = "4k3/P7/8/8/8/8/8/4K3 w - - 0 40", promo = addLine(EMPTY_TREE, [], entries(["a7a8q", "e8d7"], fen));
  const promoPgn = treeToPgn(promo, fen);
  expect(promoPgn).toContain('[SetUp "1"]'); expect(promoPgn).toContain(`[FEN "${fen}"]`); expect(promoPgn).toContain("40. a8=Q+ Kd7");
  expect(parsePgnTree(promoPgn).children).toEqual(promo.children);
});

test("PGN import: annotation suffixes, clock commands, nested lines, legality and limits", () => {
  const tree = parsePgnTree('[Event "x"]\n\n1. e4! {[%clk 0:05:00] Good} e5 (1... c5!? 2. Nf3 (2. c3 d5) d6) 2. Nf3 $14 *');
  expect(tree.children[0]).toMatchObject({ id: "e2e4", san: "e4", nags: [1], comment: "Good" });
  const c5 = nodeAt(tree, ["e2e4", "c7c5"])!;
  expect(c5.nags).toEqual([5]);
  expect(c5.children.map(n => n.san)).toEqual(["Nf3", "c3"]);
  expect(nodeAt(tree, ["e2e4", "c7c5", "c2c3", "d7d5"])?.id).toBe("e2e4.c7c5.c2c3.d7d5");
  expect(nodeAt(tree, ["e2e4", "e7e5", "g1f3"])?.nags).toEqual([14]);
  expect(() => parsePgnTree("1. e4 e5 (1... d5 2. Nf3 Kd7 3. Ke3) *")).toThrow(/Ply 5: Ke3/);
  expect(() => parsePgnTree("1. e4 e5 2. Ke3 *")).toThrow(/Ply 3/);
  expect(() => parsePgnTree("x".repeat(1024 * 1024 + 1))).toThrow(/1 MB/);
  expect(parsePgnTree("1. e4 (1. d4) (1. d4) e5 *").children.map(n => n.uci)).toEqual(["e2e4", "d2d4"]);
  expect(parsePgnTree("1. e4 *\n\n1. d4 *").warnings).toContain("Loaded the first of 2 games");
});

test("PGN tree endpoint validates the body and returns the parsed tree", async () => {
  const ok = await pgnTree(new Request("http://x/api/pgn/tree", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ pgn: "1. d4 (1. c4) d5 *" }) }));
  const body = await ok.json();
  expect(body.children.map((n: { san: string }) => n.san)).toEqual(["d4", "c4"]);
  await expect(pgnTree(new Request("http://x/api/pgn/tree", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ pgn: "" }) }))).rejects.toThrow();
});

test("opening names use the vendored default or a local override and pick the deepest match", async () => {
  const tsv = "eco\tname\tpgn\nC20\tKing's Pawn Game\t1. e4 e5\nC40\tKing's Knight Opening\t1. e4 e5 2. Nf3\nB20\tSicilian Defense\t1. e4 c5\nX00\tBroken\t1. e4 Ke7 2. Kf9\n";
  const table = parseOpenings(tsv);
  expect(table.size).toBe(3);
  const fens = [START_FEN, ...entries(["e2e4", "e7e5", "g1f3", "b8c6"]).map(e => e.fen)];
  expect(deepestOpening(table, fens)).toEqual({ eco: "C40", name: "King's Knight Opening", ply: 3 });
  expect(deepestOpening(table, fens.slice(0, 2))).toBeNull();
  expect(parseOpenings("no header\n1. e4").size).toBe(0);
  const dir = mkdtempSync(join(tmpdir(), "luna-openings-")); dirs.push(dir);
  const db = join(dir, "app.db");
  expect(openingsPath(db)).toEndWith("vendor/chess-openings/openings.tsv");
  expect(openingTable(openingsPath(db))).not.toBeNull();
  const ask = async () => (await opening(new Request("http://x/api/opening", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ fens }) }), db)).json();
  expect((await ask()).available).toBe(true);
  writeFileSync(join(dir, "openings.tsv"), tsv);
  expect(openingsPath(db)).toBe(join(dir, "openings.tsv"));
  expect(await ask()).toEqual({ opening: { eco: "C40", name: "King's Knight Opening", ply: 3 }, available: true });
});
