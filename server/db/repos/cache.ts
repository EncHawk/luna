import type { Database } from "bun:sqlite";
import { analysisResultSchema } from "../../../shared/schemas";
import type { AnalysisResult } from "../../../shared/types";

export function cacheRepository(db: Database, limit = 200000) {
  return {
    find(fen: string, engine: string, depth: number, multipv: number): AnalysisResult | null {
      const rows = db.query<{ result_json: string }, [string, string, number, number]>(
        "SELECT result_json FROM analysis_cache WHERE fen = ? AND engine = ? AND depth >= ? AND multipv >= ? ORDER BY depth, multipv, key",
      ).all(fen, engine, depth, multipv);
      for (const row of rows) {
        try { return analysisResultSchema.parse(JSON.parse(row.result_json)); } catch { /* Discard incompatible or damaged cache entries. */ }
      }
      return null;
    },
    put(key: string, fen: string, engine: string, result: AnalysisResult) {
      db.transaction(() => {
        db.query(`INSERT INTO analysis_cache VALUES (?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT(key) DO UPDATE SET fen=excluded.fen, depth=excluded.depth, multipv=excluded.multipv,
          result_json=excluded.result_json, created_at=excluded.created_at WHERE excluded.depth >= analysis_cache.depth OR excluded.fen != analysis_cache.fen`)
          .run(key, fen, engine, result.depth, result.multipv, JSON.stringify(result), Date.now());
        db.query("DELETE FROM analysis_cache WHERE key IN (SELECT key FROM analysis_cache ORDER BY created_at DESC, rowid DESC LIMIT -1 OFFSET ?)").run(limit);
      })();
    },
  };
}
