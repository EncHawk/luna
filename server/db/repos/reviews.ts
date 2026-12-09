import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import type { Game, Review, ReviewPly, ReviewRequest } from "../../../shared/types";

export function reviewsRepository(db: Database) {
  db.query("UPDATE reviews SET status='failed', error='Review interrupted by server restart', finished_at=? WHERE status IN ('queued','running')").run(Date.now());
  const get = (id: string): Review => {
    const row = db.query<{ id: string; game_id: string; status: Review["status"]; depth: number; multipv: number; side: Game["side"] | null; progress_done: number; progress_total: number; accuracy_white: number | null; accuracy_black: number | null; error: string | null }, [string]>("SELECT * FROM reviews WHERE id=?").get(id);
    if (!row) throw new AppError("not_found", "Review not found");
    const plies = db.query<{ ply_json: string }, [string]>("SELECT ply_json FROM review_plies WHERE review_id=? ORDER BY ply").all(id).map(p => JSON.parse(p.ply_json) as ReviewPly);
    const counts: Review["counts"] = { best: 0, good: 0, inaccuracy: 0, mistake: 0, blunder: 0, only_move: 0 };
    for (const ply of plies) counts[ply.classification]++;
    return { id, gameId: row.game_id, status: row.status, depth: row.depth, multipv: row.multipv, ...(row.side ? { side: row.side } : {}), progress: { done: row.progress_done, total: row.progress_total }, accuracy: { white: row.accuracy_white, black: row.accuracy_black }, counts, error: row.error, plies };
  };
  return {
    get,
    create(game: Game, options: ReviewRequest): Review {
      const id = crypto.randomUUID();
      db.query("INSERT INTO reviews VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)").run(id, game.id, "queued", options.depth, options.multipv, options.side ?? game.side ?? null, 0, game.plies.length, null, null, null, Date.now(), null);
      return get(id);
    },
    update(id: string, status: Review["status"], accuracy: Review["accuracy"], error: string | null = null) {
      db.query("UPDATE reviews SET status=?, accuracy_white=?, accuracy_black=?, error=?, finished_at=? WHERE id=?").run(status, accuracy.white, accuracy.black, error, ["done", "failed", "cancelled"].includes(status) ? Date.now() : null, id);
    },
    addPly(id: string, ply: ReviewPly, accuracy: Review["accuracy"]) {
      db.transaction(() => {
        db.query("INSERT INTO review_plies VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").run(id, ply.ply, ply.color, ply.fenBefore, ply.fenAfter, ply.uci, ply.san, ply.winBefore, ply.winAfter, ply.loss, ply.classification, JSON.stringify(ply.flags), ply.bestMove.uci, JSON.stringify({ before: ply.analysis, after: ply.afterAnalysis }), JSON.stringify(ply.tags), JSON.stringify(ply));
        db.query("UPDATE reviews SET progress_done=?, accuracy_white=?, accuracy_black=? WHERE id=?").run(ply.ply, accuracy.white, accuracy.black, id);
      })();
    },
  };
}
