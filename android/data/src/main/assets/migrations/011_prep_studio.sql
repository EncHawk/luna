CREATE TABLE prep_studies (id TEXT PRIMARY KEY, title TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL);
CREATE TABLE prep_chapters (id TEXT PRIMARY KEY, study_id TEXT NOT NULL REFERENCES prep_studies(id) ON DELETE CASCADE, title TEXT NOT NULL, ordinal INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0, chapter_json TEXT NOT NULL);
CREATE INDEX prep_chapters_study ON prep_chapters(study_id, ordinal, id);

CREATE TABLE prep_explorations (id TEXT PRIMARY KEY, chapter_id TEXT NOT NULL REFERENCES prep_chapters(id) ON DELETE CASCADE, snapshot_json TEXT NOT NULL, updated_at INTEGER NOT NULL);
CREATE INDEX prep_explorations_chapter ON prep_explorations(chapter_id, updated_at);
CREATE TABLE prep_observations (id TEXT PRIMARY KEY, chapter_id TEXT REFERENCES prep_chapters(id) ON DELETE SET NULL, fen_key TEXT NOT NULL, source TEXT NOT NULL, source_id TEXT NOT NULL, created_at INTEGER NOT NULL, observation_json TEXT NOT NULL, UNIQUE(source, source_id));
CREATE INDEX prep_observations_fen ON prep_observations(fen_key, created_at);
UPDATE meta SET value='6' WHERE key='schema_version';
