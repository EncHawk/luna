CREATE TABLE IF NOT EXISTS opening_prep_cache (
  fen TEXT NOT NULL,
  options TEXT NOT NULL,
  result_json TEXT NOT NULL,
  PRIMARY KEY (fen, options)
);
UPDATE meta SET value = '5' WHERE key = 'schema_version';
