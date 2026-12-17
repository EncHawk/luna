CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL);
INSERT INTO meta VALUES ('schema_version', '1');
CREATE TABLE analysis_cache (
  key TEXT PRIMARY KEY, fen TEXT NOT NULL, engine TEXT NOT NULL, depth INTEGER NOT NULL,
  multipv INTEGER NOT NULL, result_json TEXT NOT NULL, created_at INTEGER NOT NULL
);
CREATE INDEX analysis_cache_created ON analysis_cache(created_at);
CREATE INDEX analysis_cache_lookup ON analysis_cache(fen, engine, depth, multipv);
