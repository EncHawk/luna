import { Database } from "bun:sqlite";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";
import migration from "./migrations/001_init.sql" with { type: "text" };

export function openDatabase(path: string): Database {
  if (path !== ":memory:") mkdirSync(dirname(path), { recursive: true });
  const db = new Database(path, { create: true, strict: true });
  try {
    db.exec("PRAGMA foreign_keys = ON");
    // Test a real write without installing the M2+ application schema.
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
        if (version !== "1") throw new Error(`Unsupported database schema version: ${version}`);
      }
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
