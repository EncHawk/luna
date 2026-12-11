import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import { prepFen, type PrepMemory, type PrepObservation } from "../../../shared/prep";
export function memoryRepository(db: Database) {
  const parse = (row: { observation_json: string; chapter_id: string | null }) => ({ ...JSON.parse(row.observation_json), chapterId: row.chapter_id }) as PrepObservation;
  return {
    get(id: string): PrepObservation { const row = db.query<{ observation_json: string; chapter_id: string | null }, [string]>("SELECT observation_json,chapter_id FROM prep_observations WHERE id=?").get(id); if (!row) throw new AppError("not_found", "Prep observation not found"); return parse(row); },
    find(source: PrepObservation["source"], sourceId: string): PrepObservation | null { const row = db.query<{ observation_json: string; chapter_id: string | null }, [string, string]>("SELECT observation_json,chapter_id FROM prep_observations WHERE source=? AND source_id=?").get(source, sourceId); return row ? parse(row) : null; },
    record(value: PrepObservation) {
      const previous = this.find(value.source, value.sourceId);
      if (previous && (prepFen(previous.fen) !== prepFen(value.fen) || previous.move !== value.move)) throw new AppError("bad_request", "Observation id belongs to a different move");
      if (previous && previous.classification !== null) return previous;
      const next = { ...value, id: previous?.id ?? value.id, createdAt: previous?.createdAt ?? value.createdAt };
      db.query("INSERT INTO prep_observations VALUES (?,?,?,?,?,?,?) ON CONFLICT(source,source_id) DO UPDATE SET observation_json=excluded.observation_json")
        .run(next.id, next.chapterId, prepFen(next.fen), next.source, next.sourceId, next.createdAt, JSON.stringify(next));
      return next;
    },
    list(limit = 100): PrepMemory[] {
      const groups = db.query<{ fen_key: string; seen: number; errors: number; last_seen: number }, [number]>(`SELECT fen_key,COUNT(*) AS seen,
        SUM(CASE WHEN EXISTS(SELECT 1 FROM json_each(observation_json,'$.flags') WHERE value IN ('engineMistake','repertoireDeviation')) THEN 1 ELSE 0 END) AS errors,MAX(created_at) AS last_seen
        FROM prep_observations GROUP BY fen_key ORDER BY errors DESC,seen DESC,last_seen DESC LIMIT ?`).all(limit);
      return groups.map(group => {
        const rows = db.query<{ observation_json: string; chapter_id: string | null }, [string]>("SELECT observation_json,chapter_id FROM prep_observations WHERE fen_key=? ORDER BY created_at DESC,id DESC").all(group.fen_key);
        const observations = rows.map(parse), losses = observations.filter(o => o.loss !== null).slice(0, 2), recent = losses[0]?.loss ?? null, previous = losses[1]?.loss ?? null;
        const best = observations.find(o => o.bestMove) ?? observations[0]!;
        return { fen: best.fen, seenCount: group.seen, errorCount: group.errors, lastSeen: group.last_seen, recentLoss: recent, previousLoss: previous, trend: recent === null || previous === null ? "unknown" : recent < previous - .5 ? "improving" : recent > previous + .5 ? "worsening" : "steady", flags: [...new Set(observations.flatMap(o => o.flags))], observation: best };
      });
    },
  };
}
