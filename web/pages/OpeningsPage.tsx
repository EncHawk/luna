import { Icon } from "../components/Icon";
import { useEffect, useMemo, useRef, useState } from "react";
import { START_FEN } from "../../shared/constants";
import { exploreOptionsSchema, prepFen, type Chapter, type Exploration, type ExploredPosition, type ExploreOptions, type PrepInsight, type PrepMemory, type PrepObservation, type PrepShape, type SharedPositionHit, type Study, type VariationBranch, type VariationGroup, findChapterPosition, type OpeningStarter } from "../../shared/prep";
import { searchOpenings, type OpeningLine } from "../../shared/openings";
import type { AnalysisResult, Color, Line, PositionView } from "../../shared/types";
import { addLine, adoptPath, deleteNode, lineEntries, mainContinuation, nodeAt, promoteNode, setComment, setNodeShapes, toggleNag } from "../../shared/move-tree";
import { prepRequest } from "../api/prep";
import { readSse } from "../api/stream";
import { Board } from "../components/board/Board";
import { ToastRegion, useToasts } from "../components/Toast";
import { MovePreviewProvider, PreviewMove } from "../components/board/preview";
import { LunaPanel } from "../components/LunaPanel";
import { moveTopic } from "../components/lunaTopics";
import { PvLines } from "../components/PvLines";
import { exploredTarget } from "../components/prep/previews";
import { SharedPositionsSection, VariationsSection, useExploreLookups } from "../components/prep/PrepSharing";
import { hoverLine } from "../components/board/moveHover";
import { EvalBar, evalLabel } from "../components/EvalBar";
import { BoardFrame, ControlBar, EngineHeader, PlayerStrip } from "../components/frame/BoardFrame";
import { TreeMoveTable } from "../components/frame/TreeMoveTable";
import { AnnotationEditor, ExploreFields, MemoryPosition } from "../components/prep/PrepPanels";
import { moveListModel } from "../state/tree";
import { boardOrientation, useSettingsStore } from "../state/settings";
import { EngineLineNote, useEngineLine } from "../hooks/engineLine";
import { useShortcuts } from "../hooks/shortcuts";
import { OpeningPicker } from "../components/prep/OpeningPicker";
import "../styles/openings.css";

type StudyContents = { study: Study; chapters: Chapter[] };
type TheoryView = { known: boolean; names: { eco: string; name: string }[]; moves: { uci: string; san: string; names: string[] }[] };
type PositionResult = { view: PositionView; history: { uci: string; san: string; fen: string }[]; theory: TheoryView; insights: PrepInsight[] };
type Assessment = { observation: PrepObservation; chapter: Chapter; view: PositionView; analysis: AnalysisResult | null; afterAnalysis: AnalysisResult | null; narration: { text: string; moveRefs: import("../../shared/types").MoveRef[] } | null; notice: string };
const storedOptions = () => { try { return exploreOptionsSchema.parse(JSON.parse(localStorage.getItem("prep-studio:options") ?? "{}")); } catch { return exploreOptionsSchema.parse({}); } };
export function OpeningsPage() {
  const settings = useSettingsStore(s => s.settings), [flipped, setFlipped] = useState(false), orientation = boardOrientation(settings.orientation, flipped);
  const [studies, setStudies] = useState<Study[]>([]), [studyId, setStudyId] = useState("");
  const [chapters, setChapters] = useState<Chapter[]>([]), [chapter, setChapter] = useState<Chapter | null>(null), [path, setPath] = useState<string[]>([]);
  const [catalog, setCatalog] = useState<OpeningLine[]>([]), [query, setQuery] = useState("");
  const [position, setPosition] = useState<PositionResult | null>(null), [positionLoading, setPositionLoading] = useState(false);
  const [jobs, setJobs] = useState<Exploration[]>([]), [job, setJob] = useState<Exploration | null>(null), [assessment, setAssessment] = useState<Assessment | null>(null);
  const [memory, setMemory] = useState<PrepMemory[]>([]), [options, setOptions] = useState<ExploreOptions>(storedOptions);
  const [openTab, setOpenTab] = useState<string | null>("studies"), [busy, setBusy] = useState(""), [dirty, setDirty] = useState(false);
  // Transient messages are toasts (fixed, out of flow) so they can never move the board.
  const toasts = useToasts(), setError = (message: string) => { if (message) toasts.error(message); }, setNotice = (message: string) => { if (message) toasts.info(message); };
  const [newStudy, setNewStudy] = useState("My preparation"), [newChapter, setNewChapter] = useState("New chapter"), [pgn, setPgn] = useState(""), [san, setSan] = useState("");
  const [hoverPv, setHoverPv] = useState<Line | null>(null), [progress, setProgress] = useState(""), [scanSide, setScanSide] = useState<Color>("w");
  const [starters, setStarters] = useState<OpeningStarter[]>([]), [picking, setPicking] = useState(false);
  const current = useRef(chapter), dirtyRef = useRef(dirty), pending = useRef<AbortController | null>(null), search = useRef<HTMLInputElement>(null), saving = useRef<Promise<Chapter> | null>(null);
  current.current = chapter; dirtyRef.current = dirty;
  const stop = () => { pending.current?.abort(); pending.current = null; setBusy(""); setJob(old => old?.status === "running" ? { ...old, status: "paused" } : old); setJobs(old => old.map(item => item.status === "running" ? { ...item, status: "paused" } : item)); };
  const update = (next: Chapter) => { current.current = next; dirtyRef.current = true; setChapter(next); setDirty(true); };
  const replace = (next: Chapter) => { current.current = next; dirtyRef.current = false; setChapter(next); setDirty(false); setChapters(old => old.map(item => item.id === next.id ? next : item)); };
  const save = async () => {
    if (saving.current) await saving.current;
    const value = current.current; if (!value || !dirtyRef.current) return value;
    const { id, ...body } = value, work = prepRequest<Chapter>(`chapters/${id}`, body, "PUT"); saving.current = work;
    try {
      const saved = await work;
      if (current.current?.id === value.id) {
        if (current.current === value) replace(saved);
        else { const latest = { ...current.current, revision: saved.revision }; current.current = latest; setChapter(latest); }
      }
      setError(""); setNotice("Chapter saved locally."); return current.current;
    } finally { if (saving.current === work) saving.current = null; }
  };
  const refreshMemory = async () => setMemory(await prepRequest<PrepMemory[]>("memory"));
  const loadChapter = async (next: Chapter) => {
    const signal = pending.current?.signal; await save(); if (signal?.aborted) return; replace(next); setPath(next.id.startsWith("prep-seed-") ? mainContinuation(next, []).slice(0, 6) : []); setPosition(null);
    try { localStorage.setItem("prep-studio:last", JSON.stringify({ studyId: next.studyId, chapterId: next.id })); } catch {} setAssessment(null); setJob(null); setJobs([]); setScanSide(next.repertoire ?? "w");
    const snapshots = await prepRequest<Exploration[]>(`explorations?chapterId=${encodeURIComponent(next.id)}`, undefined, "GET", signal); if (current.current?.id === next.id) { setJobs(snapshots); setJob(snapshots[0] ?? null); }
  };
  const loadStudy = async (id: string, chooseId?: string) => {
    const signal = pending.current?.signal, value = await prepRequest<StudyContents>(`studies/${id}`, undefined, "GET", signal); if (signal?.aborted) return; setStudyId(id); setChapters(value.chapters);
    const next = value.chapters.find(c => c.id === chooseId) ?? value.chapters[0];
    if (next) await loadChapter(next); else { await save(); current.current = null; setChapter(null); setPath([]); setJob(null); setJobs([]); setPosition(null); }
  };
  const act = async (label: string, action: (signal: AbortSignal) => Promise<void>) => {
    stop(); const controller = new AbortController(); pending.current = controller; setBusy(label); setError("");
    try { await action(controller.signal); }
    catch (e) { if (!controller.signal.aborted) setError(e instanceof Error ? e.message : String(e)); else setNotice("Stopped. Completed work remains saved locally."); }
    finally { if (pending.current === controller) { pending.current = null; setBusy(""); } }
  };
  useEffect(() => {
    const controller = new AbortController();
    void (async () => {
      try {
        const [items, openings] = await Promise.all([prepRequest<Study[]>("studies", undefined, "GET", controller.signal), fetch("/api/openings", { signal: controller.signal }).then(async r => { if (!r.ok) throw new Error("Opening catalog unavailable"); return r.json() as Promise<{ lines: OpeningLine[] }>; })]);
        if (controller.signal.aborted) return; setStudies(items); setCatalog(openings.lines);
        let last: { studyId?: string; chapterId?: string } = {}; try { last = JSON.parse(localStorage.getItem("prep-studio:last") ?? "{}") ?? {}; } catch {}
        const study = items.find(item => item.id === last.studyId) ?? items[0]; if (study) await loadStudy(study.id, last.chapterId); await refreshMemory();
      } catch (e) { if (!controller.signal.aborted) setError(String(e)); }
    })();
    return () => { controller.abort(); pending.current?.abort(); if (current.current && dirtyRef.current) void save().catch(() => {}); };
  }, []);
  useEffect(() => { try { localStorage.setItem("prep-studio:options", JSON.stringify(options)); } catch {} }, [options]);
  useEffect(() => {
    if (!chapter) return; const controller = new AbortController(); setPositionLoading(true);
    void prepRequest<PositionResult>("position", { fen: chapter.initialFen, moves: path }, "POST", controller.signal).then(value => { if (!controller.signal.aborted) setPosition(value); }).catch(e => { if (!controller.signal.aborted) setError(String(e)); }).finally(() => { if (!controller.signal.aborted) setPositionLoading(false); });
    return () => controller.abort();
  }, [chapter?.id, chapter?.initialFen, path.join(".")]);
  useEffect(() => {
    if (!dirty || busy) return; const timer = setTimeout(() => { void save().catch(e => setError(String(e))); }, 650); return () => clearTimeout(timer);
  }, [chapter, dirty, busy]);
  useEffect(() => { const guard = (event: BeforeUnloadEvent) => { if (dirtyRef.current) event.preventDefault(); }; window.addEventListener("beforeunload", guard); return () => window.removeEventListener("beforeunload", guard); }, []);
  const go = async (next: string[]) => { stop(); await save(); setPath(next); };
  const navigate = (next: string[]) => { walk.exit(); void go(next).catch(e => setError(String(e))); };
  const mainEnd = chapter ? [...path, ...mainContinuation(chapter, path)] : [];
  useShortcuts({ previous: () => stepBack(), next: () => stepForward(), start: () => navigate([]), end: () => navigate(mainEnd), flip: () => setFlipped(value => !value), escape: () => { if (walk.away || walk.searching) walk.exit(); else stop(); }, fen: () => { setOpenTab("theory"); setTimeout(() => search.current?.focus(), 0); } });
  const checkedOptions = () => { const parsed = exploreOptionsSchema.safeParse(options); if (!parsed.success) throw new Error("Use valid exploration depth, node, time and position budgets."); return parsed.data; };
  const exploreFrom = (resumeId?: string, endpoint = false) => void act("Exploring", async signal => {
    const saved = await save(); if (!saved) return; const selected = endpoint ? mainEnd : path; walk.exit(); setPath(selected); setOpenTab("explore"); setAssessment(null);
    const response = await fetch("/api/prep/explore", { method: "POST", headers: { "Content-Type": "application/json" }, signal, body: JSON.stringify({ chapterId: saved.id, path: selected, options: checkedOptions(), ...(resumeId ? { resumeId } : {}) }) });
    if (!response.ok) { const data = await response.json(); throw new Error(data.error?.message ?? "Exploration failed"); }
    for await (const event of readSse(response)) {
      if (signal.aborted) return; const value = JSON.parse(event.data);
      if (event.event === "error") throw new Error(value.error?.message ?? "Exploration failed");
      if (event.event === "chapter") replace(value as Chapter);
      if (event.event === "progress") setProgress(`Depth ${value.depth} · ${value.path.length} plies from chapter root`);
      if (event.event === "position") setJob(previous => previous ? { ...previous, results: [...previous.results, value as ExploredPosition] } : previous);
      if (event.event === "snapshot") { const state = value as Exploration; setJob(state); setJobs(old => [state, ...old.filter(item => item.id !== state.id)]); setProgress(`${state.results.length} / ${state.options.maxPositions} positions · ${state.status}`); }
    }
    await refreshMemory();
  });
  const play = (uci: string) => void act("Assessing move", async signal => {
    const saved = await save(); if (!saved) return;
    const next = await prepRequest<PositionResult>("position", { fen: saved.initialFen, moves: [...path, uci] }, "POST", signal);
    const tree = addLine(saved, [], next.history); update({ ...saved, children: tree.children }); setPath([...path, uci]); setPosition(next); setSan("");
    // The record endpoint owns branch persistence and repertoire membership before the new move.
    dirtyRef.current = false; setDirty(false);
    const value = await prepRequest<Assessment>("record", { id: crypto.randomUUID(), chapterId: saved.id, path, move: uci, options: checkedOptions() }, "POST", signal);
    replace(value.chapter); setAssessment(value); setNotice(value.notice || `${value.observation.classification ?? "Pending"} · move saved to repertoire memory.`); setOpenTab("insights"); await refreshMemory();
  });
  const selected = chapter && path.length ? nodeAt(chapter, path) : null;
  const shapes = selected?.shapes ?? (path.length ? [] : chapter?.rootShapes ?? []);
  const editShapes = (next: PrepShape[]) => { if (!chapter || busy) return; update(path.length ? { ...chapter, children: setNodeShapes(chapter, path, next).children } : { ...chapter, rootShapes: next }); };
  const currentFen = path.length && chapter ? nodeAt(chapter, path)?.fen : chapter?.initialFen;
  const explored = [...[...jobs].reverse().flatMap(item => item.results), ...(job?.results ?? [])].findLast(result => prepFen(result.analysis.fen) === prepFen(currentFen ?? START_FEN));
  const analysis = explored?.analysis ?? (assessment && prepFen(assessment.view.fen) === prepFen(currentFen ?? "") ? assessment.afterAnalysis : null);
  // Past the end of the chapter's line, forward walks Stockfish's own line. It stays off the chapter and out of repertoire memory.
  const walk = useEngineLine(chapter && currentFen ? { id: `${chapter.id} ${path.join(".")}`, fen: currentFen, known: analysis } : null);
  const stepBack = () => { if (walk.away) walk.prev(); else navigate(path.slice(0, -1)); };
  const stepForward = () => {
    const next = path.length ? selected?.children[0] : chapter?.children[0];
    if (next && !walk.away) navigate([...path, next.uci]); else if (!busy && !positionLoading) walk.next();
  };
  const hasNext = !walk.away && !!(path.length ? selected?.children.length : chapter?.children.length);
  const engineShown = walk.away ? walk.analysis : analysis, playShown = walk.away ? walk.play : play;
  const lookups = useExploreLookups(chapter?.id, chapter?.revision, path, analysis?.lines.map(line => line.pvUci.slice(0, 16)) ?? [], jobs.reduce((count, item) => count + item.results.length, 0) + (job?.results.length ?? 0), !!chapter && openTab === "explore");
  const matches = useMemo(() => searchOpenings(catalog, query), [catalog, query]);
  const createStudy = () => void act("Creating study", async signal => { await save(); const made = await prepRequest<Study>("studies", { title: newStudy }, "POST", signal); setStudies(await prepRequest<Study[]>("studies")); await loadStudy(made.id); });
  const openPicker = () => {
    setPicking(true);
    if (!starters.length) void prepRequest<OpeningStarter[]>("starters").then(setStarters).catch(e => { setPicking(false); setError(String(e)); });
  };
  const pick = (label: string) => { setPicking(false); void act("Opening " + label, async signal => {
    await save(); const made = await prepRequest<{ studyId: string; chapterId: string; uci: string[] }>("starters", { label }, "POST", signal);
    setStudies(await prepRequest<Study[]>("studies")); await loadStudy(made.studyId, made.chapterId); if (!signal.aborted) setPath(made.uci);
  }); };
  const addChapter = () => void act("Creating chapter", async signal => { if (!studyId) return; await save(); const made = await prepRequest<Chapter>("chapters", { studyId, title: newChapter, repertoire: chapter?.repertoire ?? null }, "POST", signal); await loadStudy(studyId, made.id); });
  const openMemory = (item: PrepMemory) => void act("Opening problem", async signal => {
    await save(); const owner = chapter?.studyId ?? studyId; if (!owner) throw new Error("Create a study first.");
    let candidates = chapters;
    if (item.observation.chapterId && !candidates.some(c => c.id === item.observation.chapterId)) {
      try { candidates = [...candidates, await prepRequest<Chapter>(`chapters/${item.observation.chapterId}`, undefined, "GET", signal)]; } catch { /* Deleted chapters leave their local insight memory intact. */ }
    }
    for (const candidate of candidates) { const found = findChapterPosition(candidate, item.fen); if (found) { await loadStudy(candidate.studyId, candidate.id); setPath(found); setOpenTab("insights"); return; } }
    const made = await prepRequest<Chapter>("chapters", { studyId: owner, title: "Memory review position", initialFen: item.fen, repertoire: item.observation.side ?? null }, "POST", signal); await loadStudy(owner, made.id); setOpenTab("insights");
  });
  const scan = () => void act("Scanning local games", async signal => {
    let offset = 0, created = 0, games = 0, pendingCount = 0; let more = true;
    while (more && !signal.aborted) { const result = await prepRequest<{ nextOffset: number; hasMore: boolean; created: number; games: number; pending: number; skippedUnknownSide: number }>("scan", { side: scanSide, offset, limit: 50, options: checkedOptions() }, "POST", signal); offset = result.nextOffset; more = result.hasMore; created += result.created; games += result.games; pendingCount += result.pending; setNotice(`Scanned ${games} local games; ${created} new observations, ${pendingCount} pending verdicts. No engine batch was run.`); }
    await refreshMemory();
  });
  const reload = () => void act("Reloading", async () => { dirtyRef.current = false; setDirty(false); if (chapter) await loadStudy(chapter.studyId, chapter.id); });
  const studiesPanel = <section className="panel prep-panel"><h2>Studies and chapters</h2><p>Local, editable study trees. Changes save automatically after editing; revision conflicts require a reload.</p>
    <div className="button-row"><button disabled={!!busy || !chapter} onClick={reload}>Reload saved chapter</button></div>
    <div className="prep-selectors"><label>Study<select value={studyId} disabled={!!busy} onChange={event => void act("Loading study", () => loadStudy(event.target.value))}><option value="">Choose a study</option>{studies.map(item => <option key={item.id} value={item.id}>{item.title}</option>)}</select></label></div>
    <form onSubmit={event => { event.preventDefault(); createStudy(); }}><label>New study title<input required maxLength={180} value={newStudy} onChange={e => setNewStudy(e.target.value)} /></label><button disabled={!!busy}>Create study</button></form>
    {studyId && <><form onSubmit={event => { event.preventDefault(); addChapter(); }}><label>New chapter title<input required maxLength={180} value={newChapter} onChange={e => setNewChapter(e.target.value)} /></label><button disabled={!!busy}>Create chapter</button></form>
      <ol className="prep-chapters" aria-label="Study chapters">{chapters.map((item, index) => <li key={item.id}><button aria-current={chapter?.id === item.id ? "page" : undefined} disabled={!!busy} onClick={() => void act("Loading chapter", () => loadChapter(item))}>{item.title} · {item.repertoire === "w" ? "White" : item.repertoire === "b" ? "Black" : "Study"}</button><button disabled={!!busy || index === 0} aria-label={`Move ${item.title} chapter up`} onClick={() => void act("Ordering chapters", async () => { const ids = chapters.map(c => c.id); [ids[index - 1], ids[index]] = [ids[index]!, ids[index - 1]!]; await prepRequest(`studies/${studyId}`, { chapterIds: ids }, "PUT"); const value = await prepRequest<StudyContents>(`studies/${studyId}`); setChapters(value.chapters); })}><Icon name="up" /></button></li>)}</ol>
      <label>Import study PGN<textarea rows={4} value={pgn} onChange={e => setPgn(e.target.value)} placeholder="Paste one or more PGN chapters" /></label><div className="button-row"><button disabled={!!busy || !pgn.trim()} onClick={() => void act("Importing chapters", async signal => { await save(); const made = await prepRequest<Chapter[]>("import", { studyId, pgn }, "POST", signal); setPgn(""); await loadStudy(studyId, made[0]?.id); })}>Import chapters</button><a href={`/api/prep/export?studyId=${encodeURIComponent(studyId)}`} download="study.pgn">Export study PGN</a></div>
      <div className="button-row"><button disabled={!!busy || !chapter} onClick={() => { if (!chapter || !confirm("Delete this chapter?")) return; void act("Deleting chapter", async () => { dirtyRef.current = false; await prepRequest(`chapters/${chapter.id}`, undefined, "DELETE"); current.current = null; await loadStudy(studyId); }); }}>Delete chapter</button><button disabled={!!busy} onClick={() => { if (!confirm("Delete this study and its chapters?")) return; void act("Deleting study", async () => { dirtyRef.current = false; current.current = null; await prepRequest(`studies/${studyId}`, undefined, "DELETE"); const all = await prepRequest<Study[]>("studies"); setStudies(all); setChapter(null); setChapters([]); setStudyId(""); if (all[0]) await loadStudy(all[0].id); }); }}>Delete study</button></div>
      <button disabled={!!busy} onClick={() => { const title = prompt("Rename study", studies.find(s => s.id === studyId)?.title ?? ""); if (title?.trim()) void act("Renaming study", async () => { await prepRequest(`studies/${studyId}`, { title }, "PUT"); setStudies(await prepRequest<Study[]>("studies")); }); }}>Rename study</button>
    </>}
    <p>Opening names/lines: lichess-org/chess-openings, CC0 public domain. Curated mainstream names are not frequency statistics.</p>
  </section>;
  const theoryPanel = <section className="panel prep-panel"><h2>Theory and named lines</h2><p>{position?.theory.names.map(name => `${name.eco} ${name.name}`).join(" · ") || (position?.theory.known ? "A position in the bundled theory tree" : "Outside the bundled CC0 theory")}</p><ul className="opening-results">{position?.theory.moves.map(move => <li key={move.uci}><button disabled={!!busy || !chapter} aria-label={`Play book move ${move.san}`} onClick={() => play(move.uci)}><strong>{move.san}</strong> · {move.names[0]}</button></li>)}</ul>
    <label>Search openings by name or ECO<input ref={search} type="search" value={query} onChange={e => setQuery(e.target.value)} /></label><p role="status">{query ? `${matches.length} matching lines` : `${catalog.length} named CC0 lines`}</p>
    {query && <ul className="opening-results">{matches.slice(0, 50).map(line => <li key={line.id}><button disabled={!!busy || !studyId} onClick={() => void act("Adding opening", async signal => { await save(); const made = await prepRequest<Chapter>("from-opening", { studyId, openingId: line.id, repertoire: chapter?.repertoire ?? null }, "POST", signal); await loadStudy(studyId, made.id); setOpenTab("explore"); })}>{line.eco} · {line.name}</button></li>)}</ul>}
    {query && matches.length > 50 && <p>First 50 shown; refine the search to narrow the list.</p>}
  </section>;
  const openCovered = (target: { chapterId: string; studyId: string; path: string[] }) => void act("Opening chapter", async () => { await save(); await loadStudy(target.studyId, target.chapterId); setPath(target.path); });
  const addHit = (hit: SharedPositionHit) => void act("Adding transposition", async signal => {
    const saved = await save(); if (!saved) return;
    const grafted = await prepRequest<Chapter>("graft-transposition", { chapterId: saved.id, mode: hit.uncovered.length ? "both" : "order", route: hit.route.uci, alt: { fenBefore: hit.other.initialFen, uci: hit.other.uci }, continuations: hit.uncovered.slice(0, 6).map(move => move.uci) }, "POST", signal);
    update(grafted); setNotice(`Added ${hit.other.name} as tagged variations. Not saved to memory as repertoire; delete the branch to undo, or save the chapter.`);
  });
  const addBranch = (group: VariationGroup, branch: VariationBranch) => void act("Adding branch", async signal => {
    const saved = await save(); if (!saved) return;
    update(await prepRequest<Chapter>("graft-branch", { chapterId: saved.id, route: group.path, line: branch.line.uci, source: branch.source === "engine" ? "engine" : "book" }, "POST", signal));
    setNotice(`Added ${branch.first.san} line as a tagged variation. Delete the branch to undo, or save the chapter.`);
  });
  const enginePanel = <section className="panel prep-panel"><h2>Beyond-theory discovery</h2><p>Explore is explicit and bounded. Start at the line endpoint to investigate the resulting middlegame. Completed positions remain cached; stop or leave at any time.</p>
    <div className="button-row"><button disabled={!chapter || !!busy} onClick={() => exploreFrom()}>Explore current position</button><button disabled={!chapter || !!busy} onClick={() => exploreFrom(undefined, true)}>Explore line endpoint</button>{busy && <button onClick={stop}>Stop engine work</button>}</div>
    <p role="status">{progress || "No exploration started."}</p><ExploreFields value={options} onChange={setOptions} disabled={!!busy} />
    {jobs.map(item => <div className="prep-job" key={item.id}><span>{item.results.length} saved positions · {item.status} · {Math.round(item.elapsedMs)} ms spent</span><button disabled={!!busy || item.status === "complete"} onClick={() => exploreFrom(item.id)}>Resume saved exploration</button></div>)}
    {job?.results.map(result => <article className="prep-discovery" key={result.path.join(".")}><PreviewMove as="button" target={exploredTarget(result, chapter?.initialFen ?? START_FEN, { fen: currentFen ?? START_FEN, path })} onClick={() => navigate(result.path)}>Inspect explored position after {result.path.length} plies</PreviewMove><p>Depth {result.analysis.depth} · {evalLabel(result.analysis.score)} · {result.insights.filter(item => item.source !== "board").map(item => item.kind).join(" · ") || "engine line"}</p></article>)}
    <SharedPositionsSection hits={lookups.shared?.hits ?? []} truncated={!!lookups.shared?.truncated} loading={lookups.loading} error={lookups.error} busy={!!busy} onNavigate={navigate} onOpenChapter={openCovered} onAdd={addHit} />
    <VariationsSection groups={lookups.variations?.groups ?? []} truncated={!!lookups.variations?.truncated} loading={lookups.loading} busy={!!busy} onNavigate={navigate} onAdd={addBranch} />
  </section>;
  const lunaLastMove = path.length && chapter ? { fenBefore: (path.length > 1 ? nodeAt(chapter, path.slice(0, -1))?.fen : chapter.initialFen) ?? chapter.initialFen, uci: path.at(-1)! } : undefined;
  const view = position?.view, boardView = walk.view ?? view;
  const playedSan = chapter && path.length ? nodeAt(chapter, path)?.san : undefined;
  const judged = assessment && prepFen(assessment.view.fen) === prepFen(currentFen ?? "") ? assessment.observation.classification : null;
  // Luna explains the move just played from the position before it, then the other engine candidates on request.
  const playedTopic = playedSan && lunaLastMove && chapter ? moveTopic({ san: playedSan, by: view?.turn === "w" ? "b" : "w", verdict: judged, at: { fen: lunaLastMove.fenBefore,
    lastMove: path.length > 1 ? { fenBefore: (path.length > 2 ? nodeAt(chapter, path.slice(0, -2))?.fen : chapter.initialFen) ?? chapter.initialFen, uci: path.at(-2)! } : undefined } }) : undefined;
  const insightPanel = <LunaPanel fen={walk.view?.fen ?? currentFen} lastMove={walk.played ?? lunaLastMove} topic={walk.away ? undefined : playedTopic} orientation={orientation} disabled={!chapter || positionLoading} title="Luna insights"
    {...(engineShown?.lines.length ? { suggestions: ["What's the plan here?", ...engineShown.lines.slice(0, 3).map(line => `What is the idea of ${line.move.san}?`)] } : {})} />;
  const memoryPanel = <section className="panel prep-panel"><h2>Where it goes wrong</h2><p>Recurring local practice errors, repertoire deviations and opponent surprises. Pending verdicts are never guessed.</p><div className="button-row"><label>Fallback player colour for imported PGNs<select value={scanSide} onChange={event => setScanSide(event.target.value as Color)}><option value="w">White</option><option value="b">Black</option></select></label><button disabled={!!busy} onClick={scan}>Scan already-imported games</button><a href="#/train">Spaced review deck</a></div>
    {memory.filter(item => item.errorCount || item.flags.includes("unpreparedSurprise") || item.observation.classification === null).map(item => <MemoryPosition key={prepFen(item.fen)} item={item} orientation={orientation} disabled={!!busy} onOpen={() => openMemory(item)} onAssess={() => void act("Assessing saved move", async signal => { await prepRequest("assess", { observationId: item.observation.id, options: checkedOptions() }, "POST", signal); await refreshMemory(); })} onReview={() => void act("Adding review card", async signal => { const result = await prepRequest<{ created: number; skipped: number }>("review", { observationId: item.observation.id }, "POST", signal); setNotice(`${result.created} card created; ${result.skipped} already present. Review uses the existing SM-2 schedule.`); })} />)}
    {!memory.length && <p>Play moves or scan your local imported games to build repertoire memory.</p>}
  </section>;
  const annotations = chapter ? <section className="panel prep-panel"><AnnotationEditor chapter={chapter} comment={selected?.comment ?? (!path.length ? chapter.rootComment : "")} nags={selected?.nags ?? []} shapes={shapes} disabled={!!busy} canAdopt={!!path.length} onTitle={title => update({ ...chapter, title })} onRepertoire={repertoire => update({ ...chapter, repertoire })} onAdopt={() => update({ ...chapter, children: adoptPath(chapter, path).children })} onComment={text => update(path.length ? { ...chapter, children: setComment(chapter, path, text).children } : { ...chapter, rootComment: text })} onNag={nag => update({ ...chapter, children: toggleNag(chapter, path, nag).children })} onShapes={editShapes} />
    <div className="button-row"><button disabled={!path.length || !!busy} onClick={() => update({ ...chapter, children: promoteNode(chapter, path).children })}>Promote variation</button><button disabled={!path.length || !!busy} onClick={() => { update({ ...chapter, children: deleteNode(chapter, path).children }); setPath(path.slice(0, -1)); }}>Delete selected branch</button></div>
  </section> : <p>Create or select a chapter.</p>;
  const empty = hoverLine(START_FEN, []).frames[0]!;
  const strips = (color: Color) => <PlayerStrip color={color} name={color === "w" ? "White" : "Black"} toMove={(boardView?.turn ?? "w") === color} detail={chapter?.repertoire === color ? "your repertoire" : ""} />;
  return <MovePreviewProvider orientation={orientation}><OpeningPicker open={picking} starters={starters} disabled={!!busy} onPick={pick} onClose={() => setPicking(false)} /><BoardFrame page="openings" title="Prep Studio" label="Preparation study board" openTab={openTab} onOpenTab={setOpenTab} top={strips(orientation === "w" ? "b" : "w")} bottom={strips(orientation)}
    evalBar={<EvalBar score={engineShown?.score ?? null} loading={!!busy && !analysis || walk.searching} orientation={orientation} />}
    board={<Board board={boardView?.board ?? empty.board} turn={boardView?.turn ?? "w"} legalMoves={boardView?.legalMoves ?? []} orientation={orientation} interactive={!!chapter && !busy && !positionLoading && !walk.loading} onMove={playShown} shapes={walk.away ? [] : shapes} {...(walk.away ? {} : { onShapesChange: editShapes })} arrows={(hoverPv ?? engineShown?.lines[0]) ? [{ from: (hoverPv ?? engineShown!.lines[0]!).move.from, to: (hoverPv ?? engineShown!.lines[0]!).move.to, kind: "best" }] : []} {...(walk.last ? { lastMove: walk.last } : path.length && chapter ? { lastMove: { uci: path.at(-1)!, san: nodeAt(chapter, path)?.san ?? "" } } : {})} />}
    tools={<><EngineHeader label="Evaluation for White" score={engineShown?.score ?? null} depth={engineShown?.depth ?? null} status={busy || walk.searching && "playing best move…" || "explicit exploration"} />
      <div className="prep-status" role="status"><strong>{busy || (dirty ? "Unsaved changes" : "Local preparation studio")}</strong>{busy && <button onClick={stop}>Stop</button>}{dirty && <button onClick={() => void act("Saving chapter", async () => { await save(); })}>Save changes</button>}</div>
      <EngineLineNote line={walk} />
      {engineShown?.lines.length ? <PvLines lines={engineShown.lines} loading={false} disabled={!!busy || !chapter || walk.loading} max={engineShown.lines.length} fen={walk.view?.fen ?? analysis!.fen} onHover={setHoverPv} onPlay={playShown} /> : null}
      <div className="prep-opening"><button className="primary" disabled={!!busy} onClick={openPicker}>{chapter ? `${chapter.title} · change opening` : "Choose an opening"}</button></div>
      <form className="prep-move-form" onSubmit={event => { event.preventDefault(); const move = view?.legalMoves.find(move => move.san === san.trim() || move.uci === san.trim()); if (!move) setError("Choose a legal SAN or UCI move from the displayed position."); else play(move.uci); }}><label htmlFor="prep-move">Play SAN or UCI</label><div className="button-row"><input id="prep-move" value={san} autoComplete="off" onChange={event => setSan(event.target.value)} disabled={!chapter || !!busy || positionLoading || walk.away} /><button disabled={!chapter || !!busy || positionLoading || walk.away}>Play and remember</button></div></form>
      <TreeMoveTable rows={chapter ? moveListModel(chapter, path, chapter.initialFen) : []} atStart={!path.length} onSelect={navigate} onStart={() => navigate([])} label="Chapter move tree" empty="Choose an opening to begin." />
    </>}
    tabs={[{ id: "studies", label: "Studies", content: studiesPanel }, { id: "theory", label: "Theory", content: theoryPanel }, { id: "explore", label: "Explore", content: enginePanel }, { id: "insights", label: "Insights", content: insightPanel }, { id: "memory", label: "Memory", content: memoryPanel }, { id: "annotate", label: "Annotate", content: annotations }]}
    controls={<ControlBar nav={{ first: () => navigate([]), prev: stepBack, next: stepForward, last: () => navigate(mainEnd), canPrev: !!path.length || walk.away, canNext: hasNext || !!chapter && !busy && !walk.searching && !!boardView?.legalMoves.length, canLast: hasNext }} onFlip={() => setFlipped(value => !value)} menu={<><button onClick={() => setOpenTab("studies")}>Studies and chapters</button><button disabled={!chapter || !!busy} onClick={() => exploreFrom(undefined, true)}>Explore line endpoint</button><button disabled={!dirty || !!busy} onClick={() => void act("Saving chapter", async () => { await save(); })}>Save chapter now</button><a href="#/train">Spaced review</a></>} />} /><ToastRegion toasts={toasts.toasts} onDismiss={toasts.dismiss} /></MovePreviewProvider>;
}
