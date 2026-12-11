import { Database } from "bun:sqlite";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import migration from "./migrations/001_init.sql" with { type: "text" };

import reviewMigration from "./migrations/005_review.sql" with { type: "text" };
import deckMigration from "./migrations/007_deck.sql" with { type: "text" };

import settingsMigration from "./migrations/009_settings.sql" with { type: "text" };

import prepMigration from "./migrations/010_opening_prep.sql" with { type: "text" };

import studioMigration from "./migrations/011_prep_studio.sql" with { type: "text" };

export function openDatabase(path: string): Database {
  if (path !== ":memory:") mkdirSync(dirname(path), { recursive: true });
  const db = new Database(path, { create: true, strict: true });
  try {
    db.exec("PRAGMA foreign_keys = ON");
    // Probe write access without leaving a temporary table behind.
    db.exec("BEGIN IMMEDIATE");
    try {
      db.exec(`CREATE TABLE "_doctor_${crypto.randomUUID()}" (value INTEGER)`);
    } finally {
      db.exec("ROLLBACK");
    }
    db.transaction(() => {
      const meta = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='meta'").get();
      if (!meta) db.exec(migration);
      else {
        const version = db.query<{ value: string }, []>("SELECT value FROM meta WHERE key='schema_version'").get()?.value;
        if (version !== "1" && version !== "2" && version !== "3" && version !== "4" && version !== "5" && version !== "6") throw new Error(`Unsupported database schema version: ${version}`);
      }
      const version = db.query<{ value: string }, []>("SELECT value FROM meta WHERE key='schema_version'").get()!.value;
      if (version === "1") db.exec(reviewMigration);
      if (db.query<{ value: string }, []>("SELECT value FROM meta WHERE key='schema_version'").get()!.value === "2") db.exec(deckMigration);
      if (db.query<{ value: string }, []>("SELECT value FROM meta WHERE key='schema_version'").get()!.value === "3") db.exec(settingsMigration);
      if (db.query<{ value: string }, []>("SELECT value FROM meta WHERE key='schema_version'").get()!.value === "4") db.exec(prepMigration);
      if (db.query<{ value: string }, []>("SELECT value FROM meta WHERE key='schema_version'").get()!.value === "5") db.exec(studioMigration);
    })();
    return db;
  } catch (error) {
    db.close();
    throw error;
  }
}

export function databaseHealthy(db: Database | null): boolean {
  if (!db) return false;
  try { return db.query("SELECT 1 AS ok").get() !== null; }
  catch { return false; }
}
