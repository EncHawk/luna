import type { AnalysisProgress, AnalysisResult, AnalyzeOptions } from "../../shared/types";

interface PrepCache { get(fen: string, options: AnalyzeOptions): AnalysisResult | null; put(result: AnalysisResult, options: AnalyzeOptions): void }
interface Searcher { analyze(fen: string, options: AnalyzeOptions, progress?: (value: AnalysisProgress) => void): Promise<AnalysisResult> }
/** One prep search globally, even while superseded HTTP requests are still stopping. Pool limits still apply. */
export class PrepAnalysis {
  private tail: Promise<unknown> = Promise.resolve();
  constructor(private readonly analyzer: Searcher, private readonly cache: PrepCache) {}
  analyze(fen: string, options: AnalyzeOptions, progress?: (value: AnalysisProgress) => void): Promise<AnalysisResult> {
    const work = this.tail.then(async () => {
      options.signal?.throwIfAborted();
      const cached = this.cache.get(fen, options); if (cached) return cached;
      const result = await this.analyzer.analyze(fen, { ...options, exact: true, priority: 2, ...(options.movetime === undefined ? { searchTimeoutMs: 0 } : {}) }, progress);
      options.signal?.throwIfAborted();
      // A failed or incomplete depth search must be retried on the next visit.
      if (options.movetime !== undefined || options.nodeLimit !== undefined || result.terminal || result.depth >= (options.depth ?? 30)) this.cache.put(result, options);
      return result;
    });
    this.tail = work.catch(() => {});
    return work;
  }
}
/** Current position first; prefetch only ahead, with cancellation checked between positions. */
export async function prefetchLine(start: number, length: number, signal: AbortSignal, visit: (ply: number) => Promise<void>) {
  for (let ply = start; ply < length; ply++) { signal.throwIfAborted(); await visit(ply); }
}
