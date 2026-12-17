import { appendFile, mkdir } from "node:fs/promises";
import { dirname } from "node:path";
import type { Level } from "../../shared/types";
export interface GapEntry { fen: string; move?: string; level: Level; reason: string; detector?: string }
export interface GapLog { record(entry: GapEntry): Promise<void>; export(): Promise<Response> }
/** Local-only append log. The server chooses the path beside its app DB, never from a request. */
export class FileGapLog implements GapLog {
    private pending: Promise<void> = Promise.resolve();
    constructor(readonly path: string) {}
    record(entry: GapEntry): Promise<void> {
        const row = JSON.stringify({ at: new Date().toISOString(), ...entry });
        const write = this.pending.catch(() => {}).then(async () => {
            await mkdir(dirname(this.path), { recursive: true });
            await appendFile(this.path, row + "\n", { mode: 0o600 });
        });
        this.pending = write;
        return write;
    }
    async export(): Promise<Response> {
        await this.pending.catch(() => {});
        const file = Bun.file(this.path);
        return new Response(await file.exists() ? file : "", { headers: {
            "Content-Type": "application/x-ndjson", "Content-Disposition": 'attachment; filename="narration-gaps.jsonl"', "Cache-Control": "no-store",
        } });
    }
}
