import { createHash } from "node:crypto";
import type { AnalysisResult } from "../../shared/types";

export function cacheKey(fen: string, engine: string, multipv: number): string {
  return createHash("sha1").update(JSON.stringify([fen.split(" ").slice(0, 4).join(" "), engine, multipv])).digest("hex");
}
export interface CacheRepository {
  find(fen: string, engine: string, depth: number, multipv: number): AnalysisResult | null;
  put(key: string, fen: string, engine: string, result: AnalysisResult): void;
}
export class AnalysisCache {
  constructor(private readonly repository: CacheRepository) {}
  get(fen: string, engine: string, depth: number, multipv: number): AnalysisResult | null {
    const result = this.repository.find(fen, engine, depth, multipv);
    if (!result) return null;
    const lines = result.lines.slice(0, multipv);
    return { ...result, fen, multipv, lines, score: lines[0]?.score ?? result.score };
  }
  put(engine: string, result: AnalysisResult) {
    if (!result.terminal && result.lines.length) this.repository.put(cacheKey(result.fen, engine, result.multipv), result.fen, engine, result);
  }
}
