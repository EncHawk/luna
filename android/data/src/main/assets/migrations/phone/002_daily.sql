-- Phone-only: the accounts Luna follows, how far each was read, and what the player got wrong in real games.
-- The puzzles themselves are ordinary rows of cards and card_log, so there is one memory.
CREATE TABLE daily_players (
 site TEXT NOT NULL, player TEXT NOT NULL, username TEXT NOT NULL, followed INTEGER NOT NULL,
 newest_at INTEGER, backlog_from INTEGER, backlog_to INTEGER,
 synced_at INTEGER, wait_until INTEGER, retry_at INTEGER, error TEXT,
 PRIMARY KEY(site, player)
);
CREATE TABLE daily_games (
 site TEXT NOT NULL, player TEXT NOT NULL, source_id TEXT NOT NULL, game_id TEXT REFERENCES games(id) ON DELETE SET NULL,
 side TEXT, played_at INTEGER NOT NULL, state TEXT NOT NULL, note TEXT, attempts INTEGER NOT NULL, puzzles INTEGER NOT NULL, done_at INTEGER, counted INTEGER NOT NULL,
 review_id TEXT REFERENCES reviews(id) ON DELETE SET NULL,
 PRIMARY KEY(site, player, source_id)
);
CREATE INDEX daily_games_state ON daily_games(state, played_at);
CREATE INDEX daily_games_review ON daily_games(review_id);
CREATE TABLE daily_mistakes (
 site TEXT NOT NULL, player TEXT NOT NULL, source_id TEXT NOT NULL, ply INTEGER NOT NULL,
 fen TEXT NOT NULL, played_uci TEXT NOT NULL, tags_json TEXT NOT NULL, phase TEXT NOT NULL, loss REAL NOT NULL,
 card_id TEXT REFERENCES cards(id) ON DELETE SET NULL, repeated INTEGER NOT NULL, played_at INTEGER NOT NULL, noted_at INTEGER NOT NULL,
 PRIMARY KEY(site, player, source_id, ply)
);
CREATE INDEX daily_mistakes_card ON daily_mistakes(card_id);
CREATE TABLE daily_sets (
 day TEXT NOT NULL, position INTEGER NOT NULL, card_id TEXT NOT NULL REFERENCES cards(id) ON DELETE CASCADE, reason TEXT NOT NULL,
 PRIMARY KEY(day, position), UNIQUE(day, card_id)
);
CREATE INDEX daily_sets_card ON daily_sets(card_id);
CREATE TABLE daily_syncs (finished_at INTEGER NOT NULL, new_games INTEGER NOT NULL, new_puzzles INTEGER NOT NULL);
INSERT OR REPLACE INTO meta VALUES ('phone_schema_version', '2');
