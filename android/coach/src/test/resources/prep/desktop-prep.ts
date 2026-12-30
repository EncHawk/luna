// Writes desktop-prep.json from the desktop sources: bun desktop-prep.ts desktop-prep.json

import { readFileSync, writeFileSync } from "node:fs";
const L = `${import.meta.dir}/../../../../../../`; // the repository root
const { parseOpeningLines } = await import(L + "server/chess/openings");
const { Theory } = await import(L + "server/prep/theory");
const { openingStarters, starterSeed, CURATED_OPENINGS } = await import(L + "server/prep/seeds");
const { findSharedPositions, sharedQueries } = await import(L + "server/prep/transpositions");
const { variationGroups } = await import(L + "server/prep/variations");
const { middlegameInsights } = await import(L + "server/prep/insights");
const { importChapters } = await import(L + "server/prep/studies");
const { naturalCandidate } = await import(L + "server/chess/prep-mistake");
const { Position } = await import(L + "server/chess/position");
const lines = parseOpeningLines(readFileSync(L + "vendor/chess-openings/openings.tsv", "utf8")), theory = new Theory(lines);
let nodes = 0; for (const list of theory.arrivals.values()) nodes += list.length;
const leaves = (ns: any[], sans: string[] = []): string[] => ns.flatMap(n => n.children.length ? leaves(n.children, [...sans, n.san]) : [[...sans, n.san].join(" ")]);
const START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
const fens = [START, "rnbqkbnr/pp1ppppp/8/2p5/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2", "r1bqkbnr/pppp1ppp/2n5/4p3/4P3/5N2/PPPP1PPP/RNBQKB1R w KQkq - 2 3", "rnbqk2r/ppppppbp/5np1/8/2PP4/2N5/PP2PPPP/R1BQKBNR w KQkq - 2 4", "8/8/8/8/8/8/8/K1k5 w - - 0 1"];
let revision = 0; // the desktop caches lookups by chapter id and revision
const chapter = (id: string, title: string, pgn: string) => ({ ...importChapters(`[ChapterName "${title}"]\n\n${pgn} *`, "study")[0]!, id, revision: ++revision });
const shared = [["1. Nh3 d5 2. g3 e5", ""], ["1. d4 g6 2. Nf3 Bg7 3. e4", "d4 g6 Nf3 Bg7"], ["1. e4 c6 2. d4 d5 3. exd5 cxd5 4. c4 Nf6 5. Nc3", "e4 c6 d4 d5 exd5 cxd5 c4"], ["1. a3 a6 2. h3 h6 3. Nf3 Nf6", ""]];
const theirs = chapter("theirs", "Theirs", "1. Nf3 Nf6 2. a3 a6 3. h3 h6 4. e3 e6 (4... d6)");
const uci = (sans: string) => { let p = Position.fromStrictFen(START); return sans ? sans.split(" ").map(s => { const m = p.legalMoves().find((m: any) => m.san === s)!; p = p.play(m.uci); return m.uci; }) : []; };
const variations = [["1. d4 d5 2. c4 e6 (2... c6 3. Nf3 Nf6 4. Nc3 dxc4 5. a4 Bf5) 3. Nc3 Nf6 4. Bg5 Be7 5. e3 O-O 6. Nf3 h6 7. Bh4 b6", "d4 d5 c4"], ["1. e4 e5 2. Nf3 Nc6 3. Bb5 (3. Bc4 Bc5) 3... a6", ""]];
const structures = JSON.parse(readFileSync(L + "tests/fixtures/prep-structures.json", "utf8")).map((s: any) => s.fen).concat("r1bq1rk1/pp2bppp/2n1pn2/8/3P4/2N1BN2/PP2BPPP/R2Q1RK1 w - - 0 12", "rnbqkb1r/pp1ppppp/5n2/2pP4/2P5/8/PP2PPPP/RNBQKBNR b KQkq - 0 3");
const out = {
  lines: lines.length, positions: theory.positions.size, arrivals: nodes, lastLine: lines.at(-1),
  at: fens.map(fen => ({ fen, ...theory.at(fen) })),
  starters: openingStarters(lines).map((s: any) => ({ label: s.label, side: s.side, uci: s.uci, sans: s.sans })),
  seeds: CURATED_OPENINGS.map(([label]: any) => { const s = starterSeed(lines, label)!; return { id: s.id, label, moves: s.moves.uci, leaves: leaves(s.chapter.children) }; }),
  shared: shared.map(([pgn, path]) => { const c = chapter("mine", "Mine", pgn!); return { pgn, path: uci(path!), hits: findSharedPositions({ theory, chapter: c, chapters: [c, theirs], queries: sharedQueries(c, uci(path!), [], []) }).hits.map((h: any) => ({ fen: h.fen, kind: h.kind, where: h.found.where, name: h.other.name, uci: h.other.uci, san: h.other.san, covered: h.covered && { chapterId: h.covered.chapterId, path: h.covered.path }, uncovered: h.uncovered })) }; }),
  theirs: "1. Nf3 Nf6 2. a3 a6 3. h3 h6 4. e3 e6 (4... d6)",
  variations: variations.map(([pgn, path]) => { const c = chapter("v", "V", pgn!); return { pgn, path: uci(path!), groups: variationGroups({ chapter: c, path: uci(path!), theory, explored: [] }).groups.map((g: any) => ({ path: g.path, after: g.after, branches: g.branches.map((b: any) => ({ source: b.source, uci: b.line.uci, san: b.line.san, summary: b.end.summary, namedAs: b.namedAs })) })) }; }),
  insights: structures.map((fen: string) => ({ fen, items: middlegameInsights(Position.fromStrictFen(fen)).map((i: any) => ({ id: i.id, kind: i.kind, text: i.text, squares: i.squares })), natural: naturalCandidate(Position.fromStrictFen(fen), [])?.uci ?? null })),
};
writeFileSync(process.argv[2]!, JSON.stringify(out)); console.log(lines.length, theory.positions.size, nodes, JSON.stringify(out).length);
