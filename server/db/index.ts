import { Database } from "bun:sqlite";
import { mkdirSync } from "node:fs";
import { dirname } from "node:path";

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
