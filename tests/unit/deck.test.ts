import { reviewFixture } from "../fixtures/deck";
import { expect, test } from "bun:test";
import { openDatabase } from "../../server/db";
import { gamesRepository } from "../../server/db/repos/games";
import { cardsRepository } from "../../server/db/repos/cards";
import { cardsFromReview, gradeCard } from "../../server/training/deck";
import { answerQuality, scheduleCard } from "../../server/training/sm2";
import { Position } from "../../server/chess/position";
import { START_FEN } from "../../shared/constants";
import type { CardSchedule, DeckCardSource } from "../../shared/types";

const now = new Date(2026, 11, 10, 12).getTime();
const initial: CardSchedule = { dueAt: now, intervalDays: 0, ease: 2.5, reps: 0, lapses: 0, lastQuality: null };
test.each([[false, 0, 1, 1], [true, 1, 1, 3], [true, 4999, 0, 5], [true, 5000, 0, 4], [true, 60000, 0, 4]] as const)("quality correct=%s ms=%s hints=%s", (correct, ms, hintsUsed, quality) => {
  expect(answerQuality(correct, { ms, hintsUsed })).toBe(quality);
});
test.each([[0, 1.7, 0, 1], [1, 1.96, 0, 1], [2, 2.18, 0, 1], [3, 2.36, 1, 0], [4, 2.5, 1, 0], [5, 2.6, 1, 0]])("SM-2 quality %s", (q, ease, reps, lapses) => {
  const result = scheduleCard(initial, q!, now);
  expect(result.ease).toBeCloseTo(ease!); expect(result.reps).toBe(reps!); expect(result.lapses).toBe(lapses!);
  expect(result.intervalDays).toBe(1); expect(result.dueAt).toBe(now + 86400000);
});
test("SM-2 sequences: 1,6,multiply updated ease; lapse reset, relearn and ease floor", () => {
  let state = initial;
  for (const [q, days, reps] of [[5, 1, 1], [5, 6, 2], [5, 17, 3], [1, 1, 0], [4, 1, 1], [4, 6, 2]]) {
    state = scheduleCard(state, q!, state.dueAt); expect(state.intervalDays).toBe(days!); expect(state.reps).toBe(reps!);
  }
  expect(state.lapses).toBe(1);
  for (let i = 0; i < 20; i++) state = scheduleCard(state, 0, now);
  expect(state.ease).toBe(1.3); expect(() => scheduleCard(state, 6, now)).toThrow();
});

test("review creates normalized unique cards, side filtering and accepted answers within two mover-relative points", () => {
  const db = openDatabase(":memory:");
  try {
    const review = reviewFixture(db), cards = cardsFromReview(review);
    expect(cards).toHaveLength(4); expect(cardsFromReview({ ...review, side: "b" })).toHaveLength(2);
    expect(cardsFromReview({ ...review, side: "b" }, "w").every(c => c.fen.split(" ")[1] === "w")).toBe(true);
    expect(cards.every(c => c.accepted.length === 2)).toBe(true);
    expect(() => cardsFromReview({ ...review, status: "running" })).toThrow("Finish");
    const repo = cardsRepository(db); expect(repo.add(cards, now)).toEqual({ created: 4, skipped: 0 });
    const repeated = { ...review, plies: review.plies.map(p => ({ ...p, fenBefore: p.fenBefore.split(" ").slice(0, 4).join(" ") + " 40 20" })) };
    expect(repo.add(cardsFromReview(repeated), now)).toEqual({ created: 0, skipped: 4 });
    expect(db.query("SELECT ease,reps FROM cards LIMIT 1").get()).toEqual({ ease: 2.5, reps: 0 });
    const due = repo.due(20, now); expect(due).toHaveLength(4); expect(Object.keys(due[0]!).sort()).toEqual(["dueAt", "fen", "gameId", "id", "phase", "ply", "state", "tags"].sort());
    const card = due[0]!, source = cards.find(c => c.fen === card.fen)!;
    const result = repo.grade(card.id, { move: source.accepted[1]!, ms: 4999, hintsUsed: 1 }, gradeCard, now);
    expect(result.correct).toBe(true); expect(result.schedule).toMatchObject({ reps: 1, intervalDays: 1, lastQuality: 3 });
    expect(() => repo.grade(card.id, { move: source.bestUci, ms: 100, hintsUsed: 0 }, gradeCard, now)).toThrow("not due");
    expect(db.query("SELECT COUNT(*) AS n FROM card_log").get()).toEqual({ n: 1 });
    const another = repo.due(20, now)[0]!;
    expect(() => repo.grade(another.id, { move: "a1a8", ms: 1, hintsUsed: 0 }, gradeCard, now)).toThrow("legal");
    expect(repo.due(20, now)).toHaveLength(3);
    expect(repo.stats(now)).toMatchObject({ total: 4, due: 3, newRemaining: 19, byPhase: { opening: 4 }, recurringPattern: "positional" });
    gamesRepository(db).remove(review.gameId); expect(repo.stats(now).total).toBe(4); expect(repo.due(20, now)[0]!.gameId).toBeUndefined();
  } finally { db.close(); }
});
test("daily new cap survives repeated due reads; scheduled reviews bypass cap; next day resets allowance", () => {
  const db = openDatabase(":memory:");
  try {
    const repo = cardsRepository(db), review = reviewFixture(db), base = cardsFromReview(review)[0]!;
    // Distinct positions, not clocks, for 25 valid unique cards.
    const positions = [Position.fromStrictFen(START_FEN)];
    for (let i = 0; i < 24; i++) { const p = positions.at(-1)!; positions.push(p.play(p.legalMoves().find(m => !m.flags.includes("capture"))!.uci)); }
    const cards: DeckCardSource[] = positions.map(p => ({ ...base, fen: p.fen(), bestUci: p.legalMoves()[0]!.uci, playedUci: p.legalMoves()[1]!.uci, accepted: [p.legalMoves()[0]!.uci] }));
    repo.add(cards, now); expect(repo.due(100, now)).toHaveLength(20); expect(repo.due(100, now)).toHaveLength(20);
    for (const card of repo.due(100, now)) repo.grade(card.id, { move: cards.find(c => c.fen === card.fen)!.bestUci, ms: 100, hintsUsed: 0 }, gradeCard, now);
    expect(repo.due(100, now)).toHaveLength(0); expect(repo.stats(now).newRemaining).toBe(0);
    const ungraded = db.query<{ id: string }, []>("SELECT id FROM cards WHERE last_quality IS NULL LIMIT 1").get()!;
    expect(() => repo.grade(ungraded.id, { move: "a2a3", ms: 100, hintsUsed: 0 }, gradeCard, now)).toThrow("20 new");
    db.query("UPDATE cards SET due_at=? WHERE last_quality IS NOT NULL").run(now);
    expect(repo.due(100, now)).toHaveLength(20);
    expect(repo.due(100, now + 86400000)).toHaveLength(25); expect(repo.stats(now + 86400000).newRemaining).toBe(20);
  } finally { db.close(); }
});
test("normalization removes unusable en passant and clocks, while retaining legal en passant and castling rights", () => {
  const db = openDatabase(":memory:");
  try {
    const review = reviewFixture(db), base = review.plies[0]!;
    const identity = (fen: string) => {
      const p = Position.fromStrictFen(fen), move = p.legalMoves()[0]!;
      return cardsFromReview({ ...review, plies: [{ ...base, fenBefore: p.fen(), move, bestMove: move, uci: move.uci, afterAnalysis: { ...base.afterAnalysis, lines: [] } }] })[0]!.fen;
    };
    expect(identity(START_FEN.replace(" 0 1", " 17 31"))).toBe(identity(START_FEN));
    const afterE4 = Position.fromStrictFen(START_FEN).play("e2e4").fen();
    expect(identity(afterE4.replace(" - 0 1", " e3 8 20"))).toBe(identity(afterE4));
    const ep = "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1";
    expect(identity(ep)).not.toBe(identity(ep.replace(" d6 ", " - ")));
    expect(identity(START_FEN)).not.toBe(identity(START_FEN.replace(" KQkq ", " - ")));
  } finally { db.close(); }
});
test("optional threat enrichment falls back on engine timeout and respects cancellation", async () => {
  const { AppError } = await import("../../shared/errors");
  const { prepareReviewCards } = await import("../../server/training/deck");
  const db = openDatabase(":memory:");
  try {
    const review = reviewFixture(db); let calls = 0;
    const analyzer = { pool: { size: 1 }, async analyze() { calls++; throw new AppError("engine_timeout", "test timeout"); } } as unknown as import("../../server/engine/analyze").Analyzer;
    expect(await prepareReviewCards(review, undefined, analyzer, new AbortController().signal)).toHaveLength(4); expect(calls).toBe(1);
    const controller = new AbortController(); controller.abort();
    await expect(prepareReviewCards(review, undefined, analyzer, controller.signal)).rejects.toThrow("aborted"); expect(calls).toBe(1);
    expect(cardsRepository(db).stats().total).toBe(0);
  } finally { db.close(); }
});
