import { availableParallelism } from "node:os";
import { z } from "zod";

const integer = (fallback: number, min = 1, max = Number.MAX_SAFE_INTEGER) =>
  z.string().regex(/^\d+$/, "must be an integer").transform(Number)
    .pipe(z.number().int().min(min).max(max)).default(fallback);
const path = (fallback: string) => z.string().trim().min(1).refine(v => !/[\r\n\0]/.test(v), "must not contain control characters").default(fallback);
const optionalPath = z.string().trim().min(1).refine(v => !/[\r\n\0]/.test(v), "must not contain control characters").optional();

export function loadConfig(env: Record<string, string | undefined> = process.env, cores = availableParallelism()) {
  const autoInt = (fallback: number, min = 1, max = Number.MAX_SAFE_INTEGER) =>
    z.union([z.literal("auto").transform(() => fallback), integer(fallback, min, max)]).default(fallback);
  const schema = z.object({
    HOST: z.literal("127.0.0.1", { error: "must be 127.0.0.1 (local-only design rule)" }).default("127.0.0.1"),
    PORT: integer(3000, 1, 65535),
    STOCKFISH_PATH: path("stockfish"),
    ENGINE_POOL_SIZE: autoInt(Math.max(1, Math.min(4, cores - 1))),
    ENGINE_THREADS: integer(1), ENGINE_HASH_MB: integer(64), ENGINE_TIMEOUT_MS: integer(30000),
    DEFAULT_DEPTH: integer(18, 1, 30), DEFAULT_MULTIPV: integer(3, 1, 5),
    LLAMA_SERVER_PATH: path("llama-server"), NARRATOR_MODEL_PATH: path("./models/narrator.gguf"),
    NARRATOR_PROVIDER: z.enum(["auto", "ollama", "llama"]).default("auto"),
    NARRATOR_MODE: z.enum(["model", "hybrid", "template"]).default("template"),
    NARRATOR_IDLE_MINUTES: integer(30), NARRATOR_CTX: integer(8192),
    NARRATOR_THREADS: autoInt(Math.max(1, cores)), NARRATOR_GPU_LAYERS: integer(0, 0),
    NARRATOR_PRELOAD: z.enum(["true", "false"]).transform(v => v === "true").default(false),
    NARRATOR_MAX_TOKENS: integer(256),
    NARRATOR_TEMPERATURE: z.string().regex(/^(?:\d+\.?\d*|\.\d+)$/).transform(Number).pipe(z.number().min(0).max(2)).default(0.3),
    NARRATOR_PORT: autoInt(0, 1, 65535),
    LUNA_MODEL: z.string().trim().regex(/^[A-Za-z0-9._:/-]{1,120}$/, "must be an Ollama model name").default("luna"),
    LC0_PATH: optionalPath, MAIA_WEIGHTS_DIR: optionalPath,
    DB_PATH: path("./data/app.db"), LOG_LEVEL: z.enum(["debug", "info", "warn", "error"]).default("info"),
  });
  const result = schema.safeParse(env);
  if (!result.success) {
    throw new Error(`Invalid configuration: ${result.error.issues.map(i => `${i.path.join(".")}: ${i.message}`).join("; ")}`);
  }
  return Object.freeze(result.data);
}
export type Config = ReturnType<typeof loadConfig>;
