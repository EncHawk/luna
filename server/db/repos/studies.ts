import type { Database } from "bun:sqlite";
import { AppError } from "../../../shared/errors";
import type { Chapter, Study, Exploration } from "../../../shared/prep";
export function studiesRepository(db: Database) {
  const study = (id: string): Study => {
    const row = db.query<{ id: string; title: string; created_at: number; updated_at: number }, [string]>("SELECT * FROM prep_studies WHERE id=?").get(id);
    if (!row) throw new AppError("not_found", "Study not found");
    return { id: row.id, title: row.title, createdAt: row.created_at, updatedAt: row.updated_at };
  };
  const chapter = (id: string): Chapter => {
    const row = db.query<{ chapter_json: string }, [string]>("SELECT chapter_json FROM prep_chapters WHERE id=?").get(id);
    if (!row) throw new AppError("not_found", "Chapter not found"); return JSON.parse(row.chapter_json);
  };
  return {
    study, chapter,
    list(): Study[] { return db.query<{ id: string }, []>("SELECT id FROM prep_studies ORDER BY created_at,id").all().map(row => study(row.id)); },
    chapters(id: string): Chapter[] { study(id); return db.query<{ chapter_json: string }, [string]>("SELECT chapter_json FROM prep_chapters WHERE study_id=? ORDER BY ordinal,id").all(id).map(row => JSON.parse(row.chapter_json)); },
    create(title: string, id: string = crypto.randomUUID()): Study { const now = Date.now(); db.query("INSERT INTO prep_studies VALUES (?,?,?,?)").run(id, title, now, now); return study(id); },
    rename(id: string, title: string) { study(id); db.query("UPDATE prep_studies SET title=?,updated_at=? WHERE id=?").run(title, Date.now(), id); return study(id); },
    remove(id: string) { study(id); db.query("DELETE FROM prep_studies WHERE id=?").run(id); },
    add(data: Omit<Chapter, "id" | "revision">, id: string = crypto.randomUUID()): Chapter { study(data.studyId); const result = { ...data, id, revision: 0 }; const order = db.query<{ count: number }, [string]>("SELECT COUNT(*) AS count FROM prep_chapters WHERE study_id=?").get(data.studyId)!.count; db.query("INSERT INTO prep_chapters VALUES (?,?,?,?,?,?)").run(id, data.studyId, data.title, order, 0, JSON.stringify(result)); return result; },
    save(id: string, revision: number, data: Omit<Chapter, "id" | "revision">): Chapter {
      const previous = chapter(id); if (previous.studyId !== data.studyId) throw new AppError("bad_request", "Chapter cannot change study");
      const result = { ...data, id, revision: revision + 1 };
      const changed = db.query("UPDATE prep_chapters SET title=?,revision=?,chapter_json=? WHERE id=? AND revision=?").run(result.title, result.revision, JSON.stringify(result), id, revision).changes;
      if (!changed) throw new AppError("bad_request", "Chapter changed in another editor; reload before saving", { conflict: true });
      db.query("UPDATE prep_studies SET updated_at=? WHERE id=?").run(Date.now(), data.studyId); return result;
    },
    removeChapter(id: string) { chapter(id); db.query("DELETE FROM prep_chapters WHERE id=?").run(id); },
    reorder(id: string, ids: string[]) { const existing = this.chapters(id).map(c => c.id); if (ids.length !== existing.length || new Set(ids).size !== ids.length || ids.some(x => !existing.includes(x))) throw new AppError("bad_request", "Provide every chapter exactly once"); db.transaction(() => ids.forEach((chapterId, index) => db.query("UPDATE prep_chapters SET ordinal=? WHERE id=?").run(index, chapterId)))(); },
    saveExploration(value: Exploration) { db.query("INSERT INTO prep_explorations VALUES (?,?,?,?) ON CONFLICT(id) DO UPDATE SET snapshot_json=excluded.snapshot_json,updated_at=excluded.updated_at").run(value.id, value.chapterId, JSON.stringify(value), Date.now()); },
    exploration(id: string): Exploration { const row = db.query<{ snapshot_json: string }, [string]>("SELECT snapshot_json FROM prep_explorations WHERE id=?").get(id); if (!row) throw new AppError("not_found", "Exploration not found"); return JSON.parse(row.snapshot_json); },
    explorations(chapterId: string): Exploration[] { return db.query<{ snapshot_json: string }, [string]>("SELECT snapshot_json FROM prep_explorations WHERE chapter_id=? ORDER BY updated_at DESC LIMIT 20").all(chapterId).map(row => { const snapshot = JSON.parse(row.snapshot_json) as Exploration; return snapshot.status === "running" ? { ...snapshot, status: "paused" } : snapshot; }); },
  };
}
