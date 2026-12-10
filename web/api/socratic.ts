import { guessResultSchema, socraticHintSchema, socraticRoundSchema } from "../../shared/schemas";
import type { Level, SocraticStart } from "../../shared/types";
import { request } from "./client";
export const socraticApi = {
  start: (source: SocraticStart, signal?: AbortSignal) => request("/api/socratic/start", socraticRoundSchema, signal, source),
  hint: (handleId: string, signal?: AbortSignal, explanationLevel?: Level) => request("/api/socratic/hint", socraticHintSchema, signal, { handleId, ...(explanationLevel ? { explanationLevel } : {}) }),
  guess: (handleId: string, move: string, signal?: AbortSignal) => request("/api/socratic/guess", guessResultSchema, signal, { handleId, move }),
};
