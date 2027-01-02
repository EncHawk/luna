CREATE TABLE games (
 id TEXT PRIMARY KEY, source TEXT NOT NULL, source_id TEXT NOT NULL,
 white TEXT NOT NULL, black TEXT NOT NULL, result TEXT NOT NULL,
 white_elo INTEGER, black_elo INTEGER, played_at TEXT, side TEXT,
 pgn TEXT NOT NULL, imported_at INTEGER NOT NULL, game_json TEXT NOT NULL,
 UNIQUE(source, source_id)
);
CREATE TABLE reviews (
 id TEXT PRIMARY KEY, game_id TEXT NOT NULL REFERENCES games(id) ON DELETE CASCADE,
 status TEXT NOT NULL, depth INTEGER NOT NULL, multipv INTEGER NOT NULL, side TEXT,
 progress_done INTEGER NOT NULL, progress_total INTEGER NOT NULL,
 accuracy_white REAL, accuracy_black REAL, error TEXT, created_at INTEGER NOT NULL, finished_at INTEGER
);
CREATE TABLE review_plies (
 review_id TEXT NOT NULL REFERENCES reviews(id) ON DELETE CASCADE, ply INTEGER NOT NULL,
 color TEXT NOT NULL, fen_before TEXT NOT NULL, fen_after TEXT NOT NULL, uci TEXT NOT NULL, san TEXT NOT NULL,
 win_before REAL NOT NULL, win_after REAL NOT NULL, loss REAL NOT NULL, classification TEXT NOT NULL,
 flags_json TEXT NOT NULL, best_uci TEXT NOT NULL, analysis_json TEXT NOT NULL, tags_json TEXT NOT NULL,
 ply_json TEXT NOT NULL, PRIMARY KEY(review_id, ply)
);
UPDATE meta SET value = '2' WHERE key = 'schema_version';
