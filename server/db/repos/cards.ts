import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { themeTagSchema } from "../../../shared/schemas";
import type { Card, CardGrade, CardGradeResult, CardSchedule, DeckCardSource, DeckStats } from "../../../shared/types";

interface Row {
  id: string; fen: string; best_uci: string; accepted_json: string; played_uci: string; tags_json: string;
  phase: Card["phase"]; game_id: string | null; ply: number | null; due_at: number;
  interval_days: number; ease: number; reps: number; lapses: number; last_quality: number | null;
}
const publicCard = (row: Row): Card => ({ id: row.id, fen: row.fen, tags: JSON.parse(row.tags_json), phase: row.phase,
  ...(row.game_id ? { gameId: row.game_id } : {}), ...(row.ply ? { ply: row.ply } : {}), dueAt: row.due_at,
  state: row.last_quality === null ? "new" : row.reps < 2 ? "learning" : "review" });
const schedule = (row: Row): CardSchedule => ({ dueAt: row.due_at, intervalDays: row.interval_days, ease: row.ease, reps: row.reps, lapses: row.lapses, lastQuality: row.last_quality });

export function cardsRepository(db: Database) {
  const newRemaining = (now: number) => {
    const midnight = new Date(now); midnight.setHours(0, 0, 0, 0);
    const row = db.query<{ count: number }, [number]>("SELECT COUNT(*) AS count FROM (SELECT card_id FROM card_log GROUP BY card_id HAVING MIN(graded_at)>=?)").get(midnight.getTime())!;
    return Math.max(0, 20 - row.count);
  };
  return {
    add(cards: (Omit<DeckCardSource, "gameId" | "ply"> & { gameId: string | null; ply: number | null })[], now = Date.now()) {
      return db.transaction(() => {
        let created = 0;
        for (const card of cards) created += db.query("INSERT INTO cards (id,fen,best_uci,accepted_json,played_uci,tags_json,phase,game_id,ply,created_at,due_at) VALUES (?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(fen) DO NOTHING")
          .run(crypto.randomUUID(), card.fen, card.bestUci, JSON.stringify(card.accepted), card.playedUci, JSON.stringify(card.tags), card.phase, card.gameId, card.ply, now, now).changes;
        return { created, skipped: cards.length - created };
      })();
    },
    due(limit: number, now = Date.now()): Card[] {
      // Rank only new cards, so older scheduled reviews never consume their allowance.
      return db.query<Row, [number, number, number]>(`WITH due AS (
        SELECT *, SUM(CASE WHEN last_quality IS NULL THEN 1 ELSE 0 END) OVER (ORDER BY due_at, created_at, id) AS new_rank
        FROM cards WHERE due_at<=?
      ) SELECT * FROM due WHERE last_quality IS NOT NULL OR new_rank<=? ORDER BY due_at, created_at, id LIMIT ?`).all(now, newRemaining(now), limit).map(publicCard);
    },
    grade(id: string, input: CardGrade, grader: (card: DeckCardSource, previous: CardSchedule, input: CardGrade, now: number) => CardGradeResult, now = Date.now()): CardGradeResult {
      return db.transaction(() => {
        const row = db.query<Row, [string]>("SELECT * FROM cards WHERE id=?").get(id);
        if (!row) throw new AppError("not_found", "Card not found");
        if (row.due_at > now) throw new AppError("bad_request", "This card is not due");
        if (row.last_quality === null && !newRemaining(now)) throw new AppError("bad_request", "Today's 20 new cards are complete");
        const source: DeckCardSource = { ...publicCard(row), gameId: row.game_id ?? "", ply: row.ply ?? 1, bestUci: row.best_uci, accepted: JSON.parse(row.accepted_json), playedUci: row.played_uci };
        const result = grader(source, schedule(row), input, now), next = result.schedule;
        db.query("UPDATE cards SET due_at=?,interval_days=?,ease=?,reps=?,lapses=?,last_quality=? WHERE id=?").run(next.dueAt, next.intervalDays, next.ease, next.reps, next.lapses, next.lastQuality, id);
        db.query("INSERT INTO card_log VALUES (?,?,?,?,?,?,?,?)").run(crypto.randomUUID(), id, now, input.move, Number(result.correct), next.lastQuality, input.ms, input.hintsUsed);
        return result;
      })();
    },
    stats(now = Date.now()): DeckStats {
      const byTag = Object.fromEntries(themeTagSchema.options.map(tag => [tag, 0])) as DeckStats["byTag"];
      const byPhase: DeckStats["byPhase"] = { opening: 0, middlegame: 0, endgame: 0 };
      const rows = db.query<Pick<Row, "tags_json" | "phase">, []>("SELECT tags_json,phase FROM cards").all();
      for (const row of rows) { byPhase[row.phase]++; for (const tag of new Set(JSON.parse(row.tags_json) as Card["tags"])) byTag[tag]++; }
      const recurringPattern = themeTagSchema.options.filter(tag => byTag[tag] > 0).sort((a, b) => byTag[b] - byTag[a] || a.localeCompare(b))[0] ?? null;
      return { total: rows.length, due: this.due(rows.length || 1, now).length, newRemaining: newRemaining(now), byTag, byPhase, recurringPattern };
    },
  };
}
