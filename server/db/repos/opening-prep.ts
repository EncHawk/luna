import type { Database } from "bun:sqlite";
import type { AnalysisResult, AnalyzeOptions } from "../../../shared/types";
import { analysisResultSchema } from "../../../shared/schemas";

export const prepFenKey = (fen: string) => fen.split(" ").slice(0, 4).join(" ");
// Timed searches keep their actual achieved depth, never masquerade as depth-complete searches.
export const prepOptionsKey = (options: AnalyzeOptions) => JSON.stringify(["prep-v1", options.depth, options.multipv, options.movetime ?? null, ...(options.nodeLimit === undefined ? [] : ["nodes", options.nodeLimit])]);
export function prepRepository(db: Database) {
  return {
    get(fen: string, options: AnalyzeOptions): AnalysisResult | null {
      const row = db.query<{ result_json: string }, [string, string]>("SELECT result_json FROM opening_prep_cache WHERE fen=? AND options=?").get(prepFenKey(fen), prepOptionsKey(options));
      if (!row) return null;
      try { return { ...analysisResultSchema.parse(JSON.parse(row.result_json)), fen }; } catch { return null; }
    },
    put(result: AnalysisResult, options: AnalyzeOptions) {
      db.query("INSERT INTO opening_prep_cache VALUES (?, ?, ?) ON CONFLICT(fen, options) DO UPDATE SET result_json=excluded.result_json")
        .run(prepFenKey(result.fen), prepOptionsKey(options), JSON.stringify(result));
    },
  };
}
export type PrepRepository = ReturnType<typeof prepRepository>;
