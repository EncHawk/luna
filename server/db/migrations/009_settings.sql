CREATE TABLE settings (key TEXT PRIMARY KEY, value_json TEXT NOT NULL);
UPDATE meta SET value='4' WHERE key='schema_version';
