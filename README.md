# Talking Stockfish

Local Bun app in strict TypeScript. Stockfish supplies chess facts; a local narrator will explain them in later milestones. `SPEC.md` is the full plan. This checkout implements **M0 only**.

## Run

1. Install Bun **1.3.3 or newer, 1.x**, and Stockfish **16 or newer**. No binary is bundled or automatically installed.
2. Run `bun install`.
3. Copy `.env.example` to `.env`; set `STOCKFISH_PATH` if Stockfish is not on `PATH`. Paths with spaces work without shell quoting inside the value.
4. For M0, set `NARRATOR_MODE=template`. The narrator runtime arrives in M4; no model is selected in the empty `models/manifest.json` yet.
5. Run `bun run doctor`. Failures are real failures and give a nonzero exit code.
6. Run `bun run start` (or `bun run dev` for server watch mode), then `curl -i http://127.0.0.1:3000/api/health`.

Configuration comes only from environment variables; Bun also loads `.env`. Defaults and supported settings are in `.env.example` and validated together at startup. Unknown ambient environment variables are ignored. Invalid values produce one readable message and exit nonzero. `HOST` is restricted to `127.0.0.1`, and the server binds that address explicitly.

`GET /api/health` reports the actual engine name/version, state, current capacity, narrator milestone status, optional Maia availability, and SQLite status. It returns 200 when the M0 engine/database are healthy, otherwise 503. Missing Stockfish does not prevent the diagnostic route from starting: the engine fields contain `null` identity, zero capacity, and an actionable error. An unavailable SQLite file is also reported rather than hidden. Health's `ok` covers the M0 services; `narrator.state="not_implemented"` and `maia.available=false` explicitly describe deferred components.

## Verify

```sh
bun run typecheck
bun run test
bun run doctor
```

Tests use a scripted fake UCI subprocess and temporary SQLite files, requiring no real engine or model. Parser fixtures cover cp, mate, bounds, MultiPV, WDL and malformed records. Integration tests cover handshake/fragmented stdout, options, search, fresh readiness, abort/stop draining, command injection, crash/restart, timeouts and shutdown. The test command also checks import boundaries and cycles.

Doctor checks Bun, configuration, a real Stockfish UCI handshake/version/WDL search, and SQLite write access. In model/hybrid mode it additionally checks `llama-server --version` and the model's size/SHA-256 against `models/manifest.json`; absent files or manifest entries fail. Template mode explicitly skips those checks. The minimum llama.cpp build and a model will be selected in M4; doctor prints this limitation instead of inventing a supported version. Maia is optional unless either of `LC0_PATH` and `MAIA_WEIGHTS_DIR` is configured, in which case both must be usable.

## M0 boundaries and layout

- `shared/`: M0 UCI/health/error contracts and the health response schema. Future domain types and win probability are stubs.
- `server/config.ts`, `log.ts`, `index.ts`, `http/`: environment validation, JSON logging with request IDs, startup/shutdown and health.
- `server/engine/uci-{parser,process}.ts`: UCI records and one subprocess, bounded handshake, search serialization, stop draining, 30-second watchdog, crash recovery with 1/2/4-second backoff. Output scores remain relative to the side to move. `search` accepts either depth or movetime and returns a bestmove record (null for terminal engine output); `stop` waits for the matching bestmove. Aborted searches reject after draining.
- `server/chess/fen.ts`: only the chessops validation/re-serialization guard needed to keep raw FEN text out of UCI; no position API or permissive import yet.
- `server/db/`: opens SQLite and tests a rolled-back write. No application tables or migrations are installed in M0.
- `web/`, remaining server modules, and shared future modules: explicit layout stubs. No React, Zustand, board, pool, analysis API, narrator or training behavior is implemented.
- `scripts/`: doctor, server watch launcher, and import checks. Narrator eval/model download/dataset scripts are deferred until their milestones and are not advertised as working commands.
- `tests/{unit,integration,fixtures}/`: deterministic M0 tests and UCI fixtures.

M0 starts one engine rather than the M2 pool, so health reports capacity 1 when ready. `ENGINE_POOL_SIZE` is validated now and reserved for M2. Other future settings are validated but do not activate unimplemented features. `dev` watches only the backend until M1 adds the frontend bundler and React dependencies. Ctrl-C/SIGTERM closes HTTP, kills the engine (including during recovery), and closes SQLite.

## Spec decisions

- The host setting's "warn for other hosts" conflicts with design rule 4. M0 follows rule 4 and rejects other bind addresses.
- The spec lists Health fields but no null/error/unimplemented representation or status codes. M0 makes unavailable identity nullable, adds state/error, uses 503 when engine/database is down, and explicitly marks the narrator unimplemented.
- The full doctor checklist includes later optional runtimes. M0 checks them when configured/required by narrator mode; template mode needs no narrator model or llama-server. The default remains `model` as specified, so an unconfigured checkout does not fake an all-green result.
- No real recorded UCI logs were provided. The parser's checked-in fixtures are representative transcripts based on the spec's sample; the fake engine is explicitly identified as a test fixture.
- No model or minimum llama.cpp release is chosen before the M4 evaluation. The manifest is empty, and no weights, fetcher or narration behavior is fabricated.

Runtime references: [Bun subprocess API](https://bun.sh/docs/runtime/child-process), [chessops source/API](https://github.com/niklasf/chessops).
