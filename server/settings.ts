import { dirname, resolve } from "node:path";
import type { Database } from "bun:sqlite";
import { AppError } from "../shared/errors";
import { settingsSchema } from "../shared/schemas";
import type { ModelChoice, Settings, SettingsUpdate } from "../shared/types";
import type { Config } from "./config";
import { settingsRepository } from "./db/repos/settings";
import { readManifest } from "./narrator/models";

export class SettingsService {
  private current: Settings;
  private queue: Promise<unknown> = Promise.resolve();
  apply: (next: Settings, previous: Settings) => Promise<void> = async () => {};
  constructor(private readonly db: Database | null, private readonly config: Config) {
    const stored = db ? settingsRepository(db).read() : {};
    this.current = settingsSchema.parse({ depth: Math.max(8, config.DEFAULT_DEPTH), multipv: config.DEFAULT_MULTIPV, narratorMode: config.NARRATOR_MODE, ...stored });
    // Orientation no longer follows the side to move: persist the migrated White default once.
    if (db && (stored.orientation as string | undefined) === "auto") settingsRepository(db).save({ orientation: this.current.orientation });
  }
  get(): Settings { return { ...this.current }; }
  modelPath(settings = this.current) { return settings.narratorModelFile ? resolve(dirname(this.config.NARRATOR_MODEL_PATH), settings.narratorModelFile) : this.config.NARRATOR_MODEL_PATH; }
  async models(): Promise<ModelChoice[]> {
    return Promise.all((await readManifest()).map(async entry => ({ file: entry.file, name: entry.name, sizeBytes: entry.sizeBytes, installed: await Bun.file(resolve(dirname(this.config.NARRATOR_MODEL_PATH), entry.file)).exists(), minLlamaCpp: entry.minLlamaCpp, license: entry.license })));
  }
  update(patch: SettingsUpdate): Promise<Settings> {
    const work = this.queue.then(async () => {
      if (!this.db) throw new AppError("internal", "Settings storage unavailable; check DB_PATH");
      const previous = this.get(), next = settingsSchema.parse({ ...previous, ...Object.fromEntries(Object.entries(patch).filter(([, value]) => value !== undefined)) });
      if (next.narratorModelFile && next.narratorModelFile !== previous.narratorModelFile) {
        const choice = (await this.models()).find(m => m.file === next.narratorModelFile);
        if (!choice?.installed) throw new AppError("bad_request", "Choose an installed GGUF from the pinned model manifest; follow the README to install one");
      }
      await this.apply(next, previous);
      try { settingsRepository(this.db).save(Object.fromEntries(Object.keys(patch).filter(key => patch[key as keyof Settings] !== undefined).map(key => [key, next[key as keyof Settings]]))); }
      catch (error) { await this.apply(previous, next); throw error; }
      this.current = next;
      return this.get();
    });
    this.queue = work.catch(() => {});
    return work;
  }
}
