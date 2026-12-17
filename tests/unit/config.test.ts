import { expect, test } from "bun:test";
import { loadConfig } from "../../server/config";

test("defaults, automatic pool size and narrator port", () => {
  const config = loadConfig({}, 8);
  expect(config).toMatchObject({ HOST: "127.0.0.1", PORT: 3000, STOCKFISH_PATH: "stockfish", ENGINE_POOL_SIZE: 4, ENGINE_THREADS: 1, ENGINE_HASH_MB: 64, ENGINE_TIMEOUT_MS: 30000, DEFAULT_DEPTH: 18, DEFAULT_MULTIPV: 3, NARRATOR_PRELOAD: false, NARRATOR_TEMPERATURE: 0.3, NARRATOR_PORT: 0, NARRATOR_MODE: "template", NARRATOR_MAX_TOKENS: 256, DB_PATH: "./data/app.db", LOG_LEVEL: "info" });
  expect(loadConfig({ ENGINE_POOL_SIZE: "auto", NARRATOR_THREADS: "auto", NARRATOR_PORT: "auto" }, 1).ENGINE_POOL_SIZE).toBe(1);
  expect(loadConfig({}, 2).ENGINE_POOL_SIZE).toBe(1);
  expect(Object.isFrozen(config)).toBe(true);
});
test("environment overrides use explicit parsing", () => {
  const config = loadConfig({ PORT: "4567", ENGINE_POOL_SIZE: "2", NARRATOR_PRELOAD: "false", NARRATOR_TEMPERATURE: "0", NARRATOR_MODE: "template", NARRATOR_PORT: "8001", ENGINE_HASH_MB: "128", STOCKFISH_PATH: "/a path/stockfish", LOG_LEVEL: "debug" });
  expect(config).toMatchObject({ PORT: 4567, ENGINE_POOL_SIZE: 2, NARRATOR_PRELOAD: false, NARRATOR_TEMPERATURE: 0, NARRATOR_PORT: 8001, ENGINE_HASH_MB: 128 });
  expect(loadConfig({ NARRATOR_PRELOAD: "true" }).NARRATOR_PRELOAD).toBe(true);
});
for (const [key, value] of [
  ["HOST", "0.0.0.0"], ["HOST", "localhost"], ["PORT", "0"], ["PORT", "65536"], ["PORT", "3000x"], ["PORT", ""],
  ["ENGINE_THREADS", "1.5"], ["ENGINE_HASH_MB", "-1"], ["ENGINE_TIMEOUT_MS", "0"], ["ENGINE_POOL_SIZE", "0"],
  ["DEFAULT_DEPTH", "31"], ["DEFAULT_MULTIPV", "6"], ["NARRATOR_MODE", "remote"], ["NARRATOR_PORT", "0"],
  ["NARRATOR_PRELOAD", "yes"], ["NARRATOR_TEMPERATURE", "NaN"], ["NARRATOR_TEMPERATURE", "2.1"],
  ["NARRATOR_THREADS", "0"], ["NARRATOR_GPU_LAYERS", "-1"], ["NARRATOR_CTX", "0"], ["NARRATOR_MAX_TOKENS", "0"],
  ["NARRATOR_IDLE_MINUTES", "0"], ["LOG_LEVEL", "trace"], ["DB_PATH", " "], ["STOCKFISH_PATH", "stockfish\nquit"],
  ["LLAMA_SERVER_PATH", ""], ["NARRATOR_MODEL_PATH", ""], ["LC0_PATH", ""], ["MAIA_WEIGHTS_DIR", ""],
] as const) {
  test(`reject ${key}=${JSON.stringify(value)}`, () => expect(() => loadConfig({ [key]: value })).toThrow(key));
}
test("all field errors are reported together without exposing values", () => {
  expect(() => loadConfig({ PORT: "broken", LOG_LEVEL: "broken" })).toThrow(/Invalid configuration: PORT: .*LOG_LEVEL:/);
});
