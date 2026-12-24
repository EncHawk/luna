import { afterEach, expect, test } from "bun:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { renderToStaticMarkup } from "react-dom/server";
import { START_FEN } from "../../shared/constants";
import { openingTree, searchOpenings } from "../../shared/openings";
import { settingsSchema, settingsUpdateSchema } from "../../shared/schemas";
import type { AnalysisResult, AnalyzeOptions } from "../../shared/types";
import { Position } from "../../server/chess/position";
import { parseOpeningLines } from "../../server/chess/openings";
import { openingsPath } from "../../server/http/handlers/pgn-tree";
import { PrepAnalysis, prefetchLine } from "../../server/engine/prep";
import { openDatabase } from "../../server/db";
import { prepRepository } from "../../server/db/repos/opening-prep";
import { buildEvidencePacket } from "../../server/facts";
import { verificationContext } from "../../server/facts/narration";
import { moveTokens } from "../../server/facts/move-refs";
import { prepAlternative, prepWalkthrough } from "../../server/narrator/prep";
import { AppHeader } from "../../web/components/AppHeader";
import { MoveTable, cellsFrom } from "../../web/components/frame/BoardFrame";
import { MoveText } from "../../web/components/MoveText";
import { hoverLine } from "../../web/components/board/moveHover";

const dirs: string[] = [];
afterEach(() => { for (const dir of dirs.splice(0)) rmSync(dir, { recursive: true, force: true }); });
const temporary = () => { const dir = mkdtempSync(join(tmpdir(), "luna-prep-")); dirs.push(dir); return dir; };
const tsv = "eco\tname\tpgn\nC20\tKing's Pawn\t1. e4 e5\nC40\tKing's Knight\t1.e4 e5 2.Nf3\nB20\tSicilian Defense\t1. e4 c5\nD00\tQueen's Pawn\t1. d4 d5\nA00\tInvalid\t1. e5\n";
function analysis(fen = START_FEN, depth = 30, multipv = 3): AnalysisResult {
  const p = Position.fromStrictFen(fen);
  const choices = p.legalMoves().sort((a, b) => a.uci.localeCompare(b.uci)).slice(0, multipv);
  const lines = choices.map((move, i) => {
    let current = p.play(move.uci); const uci = [move.uci], sans = [move.san];
    for (let ply = 1; ply < 5; ply++) { const next = current.legalMoves()[0]; if (!next) break; uci.push(next.uci); sans.push(next.san); current = current.play(next.uci); }
    return { rank: i + 1, move, depth, score: { cp: 30 - i * 10, mate: null, winPct: 55 - i }, pvUci: uci, pvSan: sans };
  });
  return { fen: p.fen(), depth, multipv, engine: "Recorded test", terminal: null, winner: null, score: lines[0]!.score, lines, evidence: null };
}
test("opening parser, prefix tree and multiword name/ECO search", () => {
  const lines = parseOpeningLines(tsv); expect(lines).toHaveLength(4);
  expect(lines[1]!.sans).toEqual(["e4", "e5", "Nf3"]);
  const tree = openingTree(lines);
  expect([...tree.children.keys()]).toEqual(["e2e4", "d2d4"]);
  expect(tree.children.get("e2e4")!.children.get("e7e5")!.lines).toHaveLength(2);
  expect(searchOpenings(lines, "b20 SICILIAN").map(l => l.name)).toEqual(["Sicilian Defense"]);
  expect(searchOpenings(lines, "king knight")).toHaveLength(1);
  expect(searchOpenings(lines, "  ")).toHaveLength(4);
  expect(searchOpenings(lines, "zzz")).toHaveLength(0);
  expect(parseOpeningLines("no header")).toEqual([]);
});
test("vendored CC0 dataset is the default and beside-DB file overrides it", () => {
  const dir = temporary(), dbPath = join(dir, "app.db");
  const path = openingsPath(dbPath); expect(path).toEndWith("vendor/chess-openings/openings.tsv");
  const lines = parseOpeningLines(readFileSync(path, "utf8")); expect(lines).toHaveLength(3865);
  expect(lines.every(line => hoverLine(START_FEN, line.uci).valid)).toBe(true);
  writeFileSync(join(dir, "openings.tsv"), tsv); expect(openingsPath(dbPath)).toBe(join(dir, "openings.tsv"));
});
test("SQLite prep cache computes a normalized FEN once, including concurrent visits and reopen", async () => {
  const path = join(temporary(), "app.db"); let db = openDatabase(path), calls = 0;
  const searcher = { async analyze(fen: string, opts: AnalyzeOptions) { calls++; expect(opts.searchTimeoutMs).toBe(0); return analysis(fen, opts.depth, opts.multipv); } };
  const options = { depth: 30, multipv: 3 };
  let prep = new PrepAnalysis(searcher, prepRepository(db));
  const clocks = START_FEN.replace("0 1", "16 9");
  const [first, second] = await Promise.all([prep.analyze(START_FEN, options), prep.analyze(clocks, options)]);
  expect(calls).toBe(1); expect(first.fen).toBe(START_FEN); expect(second.fen).toBe(clocks);
  db.close(); db = openDatabase(path);
  prep = new PrepAnalysis(searcher, prepRepository(db));
  await prep.analyze(START_FEN, options); expect(calls).toBe(1);
  await prep.analyze(START_FEN, { depth: 29, multipv: 3 }); expect(calls).toBe(2);
  await prep.analyze(START_FEN, { depth: 30, multipv: 2 }); expect(calls).toBe(3);
  db.close();
});
test("time-budget results persist separately, partial depth and aborted results do not", async () => {
  const db = openDatabase(":memory:"), cache = prepRepository(db); let calls = 0;
  const prep = new PrepAnalysis({ async analyze(fen, options) { calls++; if (options.movetime) expect(options.searchTimeoutMs).toBeUndefined(); return analysis(fen, 12); } }, cache);
  try {
    const timed = { depth: 30, multipv: 3, movetime: 500 };
    await prep.analyze(START_FEN, timed); await prep.analyze(START_FEN, timed); expect(calls).toBe(1);
    await prep.analyze(START_FEN, { depth: 30, multipv: 3 }); await prep.analyze(START_FEN, { depth: 30, multipv: 3 }); expect(calls).toBe(3);
    const controller = new AbortController();
    const aborted = new PrepAnalysis({ async analyze(fen) { controller.abort(); return analysis(fen); } }, cache);
    await expect(aborted.analyze(START_FEN, { depth: 28, multipv: 3, signal: controller.signal })).rejects.toThrow();
    expect(cache.get(START_FEN, { depth: 28, multipv: 3 })).toBeNull();
  } finally { db.close(); }
});
test("prefetch starts at current ply, stays sequential, and cancellation stops ahead work", async () => {
  const controller = new AbortController(), order: number[] = []; let active = 0, maxActive = 0;
  await expect(prefetchLine(3, 12, controller.signal, async ply => { active++; maxActive = Math.max(maxActive, active); order.push(ply); await Promise.resolve(); active--; if (ply === 4) controller.abort(); })).rejects.toThrow();
  expect(order).toEqual([3, 4]); expect(maxActive).toBe(1);
});
test("superseded searches drain before the current request starts, queued aborts never search", async () => {
  const db = openDatabase(":memory:"), first = new AbortController(), queued = new AbortController();
  const started = Promise.withResolvers<void>(), drain = Promise.withResolvers<void>(), order: string[] = [];
  let calls = 0;
  const prep = new PrepAnalysis({ async analyze(fen, opts) {
    calls++; order.push(`start${calls}`);
    if (calls === 1) { started.resolve(); await new Promise<void>(resolve => opts.signal!.addEventListener("abort", () => resolve(), { once: true })); await drain.promise; order.push("stopped1"); opts.signal!.throwIfAborted(); }
    return analysis(fen);
  } }, prepRepository(db));
  try {
    const old = prep.analyze(START_FEN, { depth: 30, multipv: 3, signal: first.signal }).catch(e => e); await started.promise;
    const skipped = prep.analyze(START_FEN, { depth: 30, multipv: 3, signal: queued.signal }).catch(e => e);
    const next = prep.analyze(START_FEN, { depth: 30, multipv: 3 }); queued.abort(); first.abort();
    await Promise.resolve(); expect(calls).toBe(1); drain.resolve(); await Promise.all([old, skipped, next]);
    expect(order).toEqual(["start1", "stopped1", "start2"]);
  } finally { db.close(); }
});
test("opening walkthrough and alternatives contain only replayable, highlighted MoveRefs", () => {
  const root = Position.fromStrictFen(START_FEN), before = analysis();
  const packet = buildEvidencePacket(root, before, "e2e4", undefined, undefined, analysis(root.play("e2e4").fen()));
  const context = verificationContext(packet);
  for (const narration of [prepWalkthrough(packet, context), ...packet.lines.map(line => prepAlternative(packet, line.rank, verificationContext))]) {
    expect(narration.text.length).toBeGreaterThan(20);
    expect(narration.moveRefs).toHaveLength(moveTokens(narration.text).length);
    for (const ref of narration.moveRefs) { expect(narration.text.slice(ref.start, ref.end)).toBe(ref.san); expect(hoverLine(ref.fenBefore, ref.line).valid).toBe(true); }
    const html = renderToStaticMarkup(<MoveText {...narration} />); expect(html).toContain('class="narration-move"'); expect(html).toContain('tabindex="0"');
  }
});
test("Openings replaces Guess in nav while Review keeps its training links and Socratic route", () => {
  const html = renderToStaticMarkup(<AppHeader page="openings" />);
  expect(html).toMatch(/href="#\/openings" aria-current="page"><svg.*?<\/svg><span>Openings/); expect(html).not.toContain('href="#/socratic"'); expect(html).not.toContain("Guess");
  const review = readFileSync(new URL("../../web/pages/ReviewPage.tsx", import.meta.url), "utf8");
  expect(review).toContain("#/socratic?reviewId="); expect(review).toContain("Train this game");
  expect(readFileSync(new URL("../../web/App.tsx", import.meta.url), "utf8")).toContain('hash.startsWith("#/socratic")');
  const moves = renderToStaticMarkup(<MoveTable moves={cellsFrom(START_FEN, ["e4", "e5"])} selectedPly={1} onSelect={() => {}} label="Opening moves" />);
  expect(moves).toContain('aria-label="1. White e4"'); expect(moves).toContain('aria-label="1. Black e5"');
});
test("prep settings default to depth 30 and validate time budgets", () => {
  expect(settingsSchema.parse({})).toMatchObject({ prepDepth: 30, prepMovetime: 0 });
  expect(settingsUpdateSchema.parse({ prepDepth: 24, prepMovetime: 1000 })).toEqual({ prepDepth: 24, prepMovetime: 1000 });
  expect(settingsUpdateSchema.safeParse({ prepMovetime: -1 }).success).toBe(false);
});

test("prep HTTP stream prepares only the chosen line, prioritizes current and reuses all searches", async () => {
  const { openingRoutes } = await import("../../server/http/opening-routes");
  const { readSse } = await import("../../web/api/stream");
  const dir = temporary(), path = join(dir, "app.db"), db = openDatabase(path);
  writeFileSync(join(dir, "openings.tsv"), tsv);
  const searched: string[] = [], options: AnalyzeOptions[] = [];
  const analyzer = { async analyze(fen: string, opts: AnalyzeOptions) { searched.push(fen); options.push(opts); return analysis(fen, opts.depth, opts.multipv); } } as unknown as import("../../server/engine/analyze").Analyzer;
  const routes = openingRoutes(db, path, analyzer, (_method, handler) => async req => handler(req), () => settingsSchema.parse({}));
  try {
    const catalog = await (await routes["/api/openings"](new Request("http://local/api/openings"))).json(); expect(catalog.lines).toHaveLength(4);
    const run = async () => {
      const response = await routes["/api/openings/prep"](new Request("http://local/api/openings/prep", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id: "1", ply: 1 }) }));
      const events = []; for await (const event of readSse(response)) { expect(event.event).not.toBe("error"); events.push(JSON.parse(event.data)); }
      return events;
    };
    const events = await run(), positions = events.filter(e => e.kind === "result");
    expect(positions.map(e => e.ply)).toEqual([1, 2, 3]);
    expect(searched[0]).toBe(Position.fromStrictFen(START_FEN).play("e2e4").fen());
    expect(new Set(searched).size).toBe(searched.length);
    expect(options.every(option => option.depth === 30 && option.searchTimeoutMs === 0)).toBe(true);
    expect(events[1].kind).toBe("analysis");
    expect(positions[0].result.sections.some((section: { title: string }) => section.title.startsWith("Book move"))).toBe(true);
    const count = searched.length; await run(); expect(searched).toHaveLength(count);
    await expect(routes["/api/openings/prep"](new Request("http://local", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id: "999", ply: 1 }) }))).rejects.toThrow("valid opening");
  } finally { db.close(); }
});

test("an opening mistake gets a verified refutation with rooted reply MoveRefs", () => {
  const root = Position.fromStrictFen(START_FEN).play("f2f3").play("e7e5"), after = root.play("g2g4");
  const before = analysis(root.fen()), response = analysis(after.fen());
  const mate = after.legalMoves().find(move => move.uci === "d8h4")!;
  response.lines = [{ rank: 1, move: mate, depth: 30, score: { cp: null, mate: -1, winPct: 0 }, pvUci: [mate.uci], pvSan: [mate.san] }]; response.score = response.lines[0]!.score;
  const packet = buildEvidencePacket(root, before, "g2g4", undefined, undefined, response);
  expect(packet.playedMove!.facts.refutation?.move.san).toBe("Qh4#");
  const narration = prepWalkthrough(packet, verificationContext(packet));
  expect(narration.text).toContain("Qh4#"); expect(narration.text).toContain("checkmate");
  const reply = narration.moveRefs.find(ref => ref.san === "Qh4#")!;
  expect(reply.fenBefore).toBe(after.fen()); expect(reply.line).toEqual(["d8h4"]);
  expect(hoverLine(reply.fenBefore, reply.line).valid).toBe(true);
  expect(narration.moveRefs).toHaveLength(moveTokens(narration.text).length);
});

test("leaving a prep HTTP stream aborts the current search and starts no prefetch", async () => {
  const { openingRoutes } = await import("../../server/http/opening-routes");
  const dir = temporary(), path = join(dir, "app.db"), db = openDatabase(path);
  writeFileSync(join(dir, "openings.tsv"), tsv);
  const started = Promise.withResolvers<void>(), stopped = Promise.withResolvers<void>(); let calls = 0;
  const analyzer = { async analyze(_fen: string, options: AnalyzeOptions) { calls++; started.resolve(); await new Promise<void>(resolve => options.signal!.addEventListener("abort", () => resolve(), { once: true })); stopped.resolve(); options.signal!.throwIfAborted(); return analysis(); } } as unknown as import("../../server/engine/analyze").Analyzer;
  const routes = openingRoutes(db, path, analyzer, (_method, handler) => async req => handler(req), () => settingsSchema.parse({}));
  try {
    const response = await routes["/api/openings/prep"](new Request("http://local/api/openings/prep", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id: "1", ply: 0 }) }));
    await started.promise; await response.body!.cancel(); await stopped.promise;
    expect(calls).toBe(1);
    expect(db.query("SELECT COUNT(*) AS count FROM opening_prep_cache").get()).toEqual({ count: 0 });
  } finally { db.close(); }
});


test("every alternative ply, including pawn SAN, links to its own PV position", () => {
  const root = Position.fromStrictFen(START_FEN), result = analysis();
  const paths = [["e2e4", "e7e5", "g1f3", "b8c6"], ["g1f3", "d7d5", "d2d4", "g8f6"]];
  result.lines = paths.map((path, index) => {
    let p = root; const sans = path.map(uci => { const move = p.legalMoves().find(move => move.uci === uci)!; p = p.play(uci); return move.san; });
    return { ...result.lines[index]!, move: root.legalMoves().find(move => move.uci === path[0])!, pvUci: path, pvSan: sans };
  });
  const packet = buildEvidencePacket(root, result);
  for (const line of packet.lines) {
    const narration = prepAlternative(packet, line.rank, verificationContext);
    expect(narration.moveRefs.length).toBeGreaterThan(0);
    for(const ref of narration.moveRefs){const index=line.pvUci.findIndex((uci,i)=>{let p=root;for(const step of line.pvUci.slice(0,i))p=p.play(step);return uci===ref.line[0]&&p.fen()===ref.fenBefore;});expect(index).toBeGreaterThanOrEqual(0);expect(ref.line).toEqual(line.pvUci.slice(index));}

  }
});
