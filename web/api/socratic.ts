import { guessResultSchema, socraticHintSchema, socraticRoundSchema } from "../../shared/schemas";
import type { SocraticStart } from "../../shared/types";
import { request } from "./client";
export const socraticApi = {
  start: (source: SocraticStart, signal?: AbortSignal) => request("/api/socratic/start", socraticRoundSchema, signal, source),
  hint: (handleId: string, signal?: AbortSignal) => request("/api/socratic/hint", socraticHintSchema, signal, { handleId }),
  guess: (handleId: string, move: string, signal?: AbortSignal) => request("/api/socratic/guess", guessResultSchema, signal, { handleId, move }),
};
