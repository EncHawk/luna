-- Phone-only (SPEC-ANDROID 2.1 explain.ts row): persists the narrator's 256-entry LRU across restarts.
-- Tracked by meta 'phone_schema_version' so the desktop 'schema_version' stays at a value the desktop accepts.
CREATE TABLE IF NOT EXISTS narration_cache (
 key TEXT PRIMARY KEY, text TEXT NOT NULL, mode TEXT NOT NULL,
 claims_json TEXT NOT NULL, metrics_json TEXT NOT NULL, created_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS narration_cache_created ON narration_cache(created_at);
INSERT OR REPLACE INTO meta VALUES ('phone_schema_version', '1');
