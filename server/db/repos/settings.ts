import type { Database } from "bun:sqlite";
import type { Settings } from "../../../shared/types";
export function settingsRepository(db: Database) {
  return {
    read(): Partial<Settings> {
      return Object.fromEntries(db.query<{ key: string; value_json: string }, []>("SELECT key,value_json FROM settings").all().map(row => [row.key, JSON.parse(row.value_json)]));
    },
    save(settings: Partial<Settings>) {
      db.transaction(() => {
        const write = db.query("INSERT INTO settings VALUES (?,?) ON CONFLICT(key) DO UPDATE SET value_json=excluded.value_json");
        for (const [key, value] of Object.entries(settings)) write.run(key, JSON.stringify(value));
      })();
    },
  };
}
