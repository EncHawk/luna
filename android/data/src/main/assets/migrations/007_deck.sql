CREATE TABLE cards (
 id TEXT PRIMARY KEY, fen TEXT NOT NULL UNIQUE, best_uci TEXT NOT NULL,
 accepted_json TEXT NOT NULL, played_uci TEXT NOT NULL, tags_json TEXT NOT NULL,
 phase TEXT NOT NULL, game_id TEXT REFERENCES games(id) ON DELETE SET NULL, ply INTEGER,
 created_at INTEGER NOT NULL, due_at INTEGER NOT NULL, interval_days INTEGER NOT NULL DEFAULT 0,
 ease REAL NOT NULL DEFAULT 2.5, reps INTEGER NOT NULL DEFAULT 0,
 lapses INTEGER NOT NULL DEFAULT 0, last_quality INTEGER
);
CREATE INDEX cards_due ON cards(due_at, created_at, id);
CREATE TABLE card_log (
 id TEXT PRIMARY KEY, card_id TEXT NOT NULL REFERENCES cards(id) ON DELETE CASCADE,
 graded_at INTEGER NOT NULL, move TEXT NOT NULL, correct INTEGER NOT NULL,
 quality INTEGER NOT NULL, ms INTEGER NOT NULL, hints_used INTEGER NOT NULL
);
CREATE INDEX card_log_card ON card_log(card_id, graded_at);
CREATE INDEX card_log_graded ON card_log(graded_at);
UPDATE meta SET value = '3' WHERE key = 'schema_version';
