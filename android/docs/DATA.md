# `:data` — storage (A9)

> **2026-12-24:** the app now runs Luna through `llama-server` and uses the internet for the model download and game import. Where this document describes the template/hybrid narrator, JNI llama.cpp or "no INTERNET", it is history; see [README](../README.md).

One SQLite database through the platform `SQLiteOpenHelper` (no Room, no new runtime dependencies). `:data` imports `:core` and `:coach`. The app stays bound to the fakes; integration I4–I6 binds these stores in `AppContainer`.

## Schema

| Step | File (assets/migrations) | Applied when | Sets |
| --- | --- | --- | --- |
| 1 | `001_init.sql` | no `meta` table | `schema_version` = 1 |
| 2 | `005_review.sql` | `schema_version` = 1 | 2 |
| 3 | `007_deck.sql` | `schema_version` = 2 | 3 |
| 4 | `009_settings.sql` | `schema_version` = 3 | 4 |
| phone 1 | `phone/001_narration_cache.sql` | `phone_schema_version` absent | `phone_schema_version` = 1 |

- **Desktop files:** files 1–4 are byte-identical to `server/db/migrations` (a host test compares them). The desktop numbering has gaps; those four files are the whole desktop schema.
- **The runner:** `Migrator` ports `server/db/index.ts`. It runs in one transaction and re-reads `meta.schema_version` before each step. It refuses any version other than 1–4 before changing anything. Re-opening a current database runs nothing.
- **Statement splitting:** `execSQL` runs one statement, so `SqlScript` splits each file. Quotes and comments are respected.
- **The phone table:** `narration_cache` has its own `meta` key, so a desktop opening the file still sees `schema_version` 4. The spec's `explain.ts` row asks for it, and the desktop keeps narrations in memory only.
- **Foreign keys:** they are on (`onConfigure`), as on the desktop (`PRAGMA foreign_keys = ON`).

## Stores (`app.luna.chess.data.store`)

| Interface | Implementation | Ports |
| --- | --- | --- |
| `GamesStore` | `SqliteGamesStore` | `repos/games.ts` (`game_json` in the desktop `Game` shape; `list` also returns each game's latest review id) |
| `ReviewsStore` | `SqliteReviewsStore` | `repos/reviews.ts` |
| `CardsStore` | `SqliteCardsStore` | `repos/cards.ts` (20 new cards a day from local midnight; `grade` takes the SM-2 grader, as the desktop does) |
| `AnalysisCacheStore` | `SqliteAnalysisCache` | `repos/cache.ts` + `engine/cache.ts` `cacheKey` (200,000 rows) |
| `NarrationCacheStore` | `NarrationCache` over `SqliteNarrationCache` | `narrator/explain.ts` cache: 256 in memory (insertion order), 2,000 rows on disk |
| `SettingsTable` + `SettingsStore` | `SqliteSettingsTable`, `StoredSettingsStore` | `repos/settings.ts`; `SettingsCodec` maps `:core` `Settings` to the desktop keys/values plus the phone keys |

`LunaData(context)` opens the database lazily and exposes every store. Touch it off the main thread.

**Opaque until A6.** The analysis results and the review plies (`analysis_json`, `flags_json`, `tags_json`, `ply_json`) are opaque, as are the cards' tags and phases (desktop codes) and the narration claims and metrics. They stay as JSON text or strings. A6/A8 types map onto them later without a schema change.

## SQL

- **Desktop statements.** Every desktop statement the phone runs is the desktop text: the `ON CONFLICT` upserts, the window-function due list and the cache prune. A host test extracts the `db.query(...)` literals from `server/db/repos/*.ts` and `index.ts` and checks each Kotlin constant against them, ignoring whitespace. It also checks that every desktop statement is either ported or on a short named list of exceptions.
- **SQLite version.** minSdk is 30, so the database is SQLite 3.28 or newer. That is enough for UPSERT (3.24) and window functions (3.25).
- **Typed binds.** `rawQuery` binds every argument as text, which would break a text `LIMIT` or a window rank compared with text. Queries go through `typedQuery`: a `CursorFactory` binds longs, doubles, strings and nulls on the `SQLiteQuery`, as bun:sqlite does. Writes use `compileStatement` with the same binds.

## Deliberate differences from the desktop

- **Phone queries.** `GamesSql.LIST` also returns each game's latest review id (one query instead of one per game). `ReviewsSql.PLIES` reads every column, not only `ply_json`.
- **Narration cache.** `narration_cache` is phone-only and is written with `INSERT OR REPLACE` (whole rows).
- **Interrupted reviews.** On restart the desktop marks queued and running reviews `failed`. The phone contract resumes them (`ReviewRepository.review`), so `ReviewsStore.interrupted()` reports them and A10 decides.
- **Settings.** The phone stores five extra keys (`engineThreads`, `engineHashMb`, `narratorIdleMinutes`, `quickReview`, `playLevel`), and the desktop's strict settings schema would reject them. A later desktop export should drop them.
  - Orientation `AUTO` is stored as `"auto"`, which the desktop reads as White.
  - Board theme `LUNA` is the desktop `slate`.
- **Game source.** `GameSource.SAMPLE` is stored as `sample`, which is phone-only.
- **Storage interfaces.** The storage-level interfaces live in `:data` for now. The spec places them in `:coach`. Move them there when A10 needs them without `:data`.

## Tests

- **Host (`:data:testDebugUnitTest`):**
  - The verbatim assets, the migration plan and runner order, idempotency and refusal (with a scripted SQL executor), and statement splitting.
  - Every `INSERT`'s placeholder count against the columns parsed from the migrations, and every ported statement against the desktop source text.
  - JSON against `JSON.stringify` output and the desktop cache key (reference values from bun).
  - Game JSON, review and card row mapping (`MapRow`), deck stats, local midnight, the settings codec and store, and the narration LRU.
- **Device (`:data:connectedDebugAndroidTest`, on the phone):**
  - Fresh, partly migrated (desktop at version 2), reopened and refused databases.
  - Foreign-key cascades, and the upsert and window SQL on the phone's SQLite.
  - Each store's round trip.
  - These need `androidx.test` runner and ext-junit (the spec lists them as allowed for device tests). They are in the version catalog but not yet in the offline Gradle cache: the first device run must resolve them online.
