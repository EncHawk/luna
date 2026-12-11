import { useEffect, useMemo, useRef, useState } from "react";
import type { AnalysisResult } from "../../shared/types";
import { START_FEN } from "../../shared/constants";
import { openingTree, searchOpenings, type OpeningLine, type PrepEvent, type PrepNarration, type PrepResult } from "../../shared/openings";
import { readSse } from "../api/stream";
import { Board } from "../components/board/Board";
import { MoveRefDelegate } from "../components/board/MoveRefDelegate";
import { hoverLine } from "../components/board/moveHover";
import { BoardFrame, ControlBar, EngineHeader, MoveTable, PlayerStrip, cellsFrom } from "../components/frame/BoardFrame";
import { EvalBar } from "../components/EvalBar";
import { MoveText } from "../components/MoveText";
import { useShortcuts } from "../hooks/shortcuts";
import { boardOrientation, useSettingsStore } from "../state/settings";
import "../styles/openings.css";

function PrepText({ narration, orientation }: { narration: PrepNarration; orientation: "w" | "b" }) {
  return <MoveRefDelegate moveRefs={narration.moveRefs} orientation={orientation}><p className="narration-text"><MoveText {...narration} /></p></MoveRefDelegate>;
}
export function OpeningsPage() {
  const preferences = useSettingsStore(), settings = preferences.settings;
  const [catalog, setCatalog] = useState<OpeningLine[]>([]), [query, setQuery] = useState("");
  const [line, setLine] = useState<OpeningLine | null>(null), [ply, setPly] = useState(0);
  const [openTab, setOpenTab] = useState<string | null>("browse"), [flipped, setFlipped] = useState(false);
  const [analyses, setAnalyses] = useState<Record<number, AnalysisResult>>({});
  const [results, setResults] = useState<Record<number, PrepResult>>({});
  const [progress, setProgress] = useState<Record<number, { depth: number; stage: string }>>({});
  const [error, setError] = useState(""), [busy, setBusy] = useState(false), [paused, setPaused] = useState(false), [retry, setRetry] = useState(0);
  const pending = useRef<AbortController | null>(null), search = useRef<HTMLInputElement>(null);
  const orientation = boardOrientation(settings.orientation, flipped);
  useEffect(() => {
    const controller = new AbortController();
    void fetch("/api/openings", { signal: controller.signal }).then(async response => {
      if (!response.ok) throw new Error("Could not load the local opening database");
      const value = await response.json(); if (!controller.signal.aborted) setCatalog(value.lines);
    }).catch(error => { if (!controller.signal.aborted) setError(String(error)); });
    return () => controller.abort();
  }, []);
  useEffect(() => { setResults({}); setAnalyses({}); setProgress({}); }, [line, settings.prepDepth, settings.prepMovetime, settings.multipv]);
  useEffect(() => {
    if (!line || !preferences.loaded || paused) { setBusy(false); return; }
    const controller = new AbortController(); pending.current = controller;
    setBusy(true); setError("");
    void (async () => {
      try {
        const response = await fetch("/api/openings/prep", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ id: line.id, ply }), signal: controller.signal });
        if (!response.ok) { const value = await response.json(); throw new Error(value.error?.message ?? "Prep analysis failed"); }
        for await (const item of readSse(response)) {
          if (controller.signal.aborted) return;
          const data = JSON.parse(item.data);
          if (item.event === "error") throw new Error(data.error?.message ?? "Prep analysis failed");
          if (item.event !== "prep") continue;
          const event = data as PrepEvent;
          if (event.kind === "analysis") setAnalyses(previous => ({ ...previous, [event.ply]: event.analysis }));
          if (event.kind === "result") setResults(previous => ({ ...previous, [event.ply]: event.result }));
          if (event.kind === "working") setProgress(previous => ({ ...previous, [event.ply]: { depth: 0, stage: event.stage } }));
          if (event.kind === "progress") setProgress(previous => ({ ...previous, [event.ply]: { depth: event.progress.depth, stage: previous[event.ply]?.stage ?? "Position" } }));
        }
      } catch (error) { if (!controller.signal.aborted) setError(error instanceof Error ? error.message : String(error)); }
      finally { if (pending.current === controller) { setBusy(false); pending.current = null; } }
    })();
    return () => { controller.abort(); if (pending.current === controller) pending.current = null; };
  }, [line, ply, preferences.loaded, settings.prepDepth, settings.prepMovetime, settings.multipv, paused, retry]);
  const tree = useMemo(() => openingTree(catalog), [catalog]);
  const frames = useMemo(() => hoverLine(START_FEN, line?.uci ?? []).frames, [line]);
  const frame = frames[ply] ?? frames[0]!, result = results[ply], currentAnalysis = result?.analysis ?? analyses[ply];
  let node = tree;
  for (const move of line?.uci.slice(0, ply) ?? []) node = node.children.get(move) ?? node;
  const matches = useMemo(() => searchOpenings(catalog, query), [catalog, query]);
  const choose = (next: OpeningLine, at = 0) => { setLine(next); setPly(at); setPaused(false); setOpenTab("explain"); };
  const go = (at: number) => setPly(Math.max(0, Math.min(line?.uci.length ?? 0, at)));
  useShortcuts({ previous: () => go(ply - 1), next: () => go(ply + 1), start: () => go(0), end: () => go(line?.uci.length ?? 0), flip: () => setFlipped(value => !value), escape: () => setPaused(true), fen: () => { setOpenTab("browse"); setTimeout(() => search.current?.focus(), 0); } });
  const browse = <section className="panel opening-browser" aria-label="Browse opening database">
    <label htmlFor="opening-search">Search openings by name or ECO</label>
    <input id="opening-search" ref={search} type="search" autoComplete="off" value={query} onChange={e => setQuery(e.target.value)} aria-describedby="opening-count" />
    {error && <p className="error" role="alert">{error}</p>}
    <p id="opening-count" role="status">{query ? `${matches.length} matching lines` : `${catalog.length} named lines · choose a continuation or search`}</p>
    {query ? <><ul className="opening-results" aria-label="Search results">{matches.slice(0, 80).map(item => <li key={item.id}><button onClick={() => choose(item)}>{item.eco} · {item.name}</button></li>)}</ul>{matches.length > 80 && <p>Showing the first 80 lines. Refine your search to find more.</p>}</> : <>
      <h2>Book continuations {ply ? `after ply ${ply}` : "from the start"}</h2>
      {ply > 0 && <button onClick={() => go(ply - 1)}>Back one move in the tree</button>}
      <ul className="opening-results" aria-label="Opening move tree">{[...node.children.values()].map(child => {
        const sample = [...child.lines].sort((a, b) => a.uci.length - b.uci.length)[0]!;
        return <li key={child.uci}><button aria-label={`${Math.floor(ply / 2) + 1}. ${ply % 2 ? "Black" : "White"} ${child.san}: ${sample.name}, ${child.lines.length} named lines`} onClick={() => choose(sample, ply + 1)}><strong>{child.san}</strong> · {sample.name}<small>{child.lines.length} named {child.lines.length === 1 ? "line" : "lines"}</small></button></li>;
      })}</ul>
      {!node.children.size && <p>This is the end of the named line. Step back to browse other branches.</p>}
    </>}
    <p className="opening-credit">Opening names and lines: lichess-org/chess-openings · CC0 public domain. Fully local, free to explore.</p>
  </section>;
  const walkthrough = <section className="panel opening-walkthrough" aria-label="Verified opening walkthrough">
    <h2>{line ? `Selected position · ${frame.turn === "w" ? "White" : "Black"} to move` : "Choose an opening"}</h2>
    <p>Hover or focus highlighted moves to replay verified lines. Evaluations are for White. Arrow keys step the book line; Escape pauses analysis.</p>
    {line && <p role="status">{paused ? "Analysis paused" : busy ? `Preparing ${Object.keys(results).length} / ${line.uci.length + 1} positions · ${progress[ply]?.stage ?? "Position"} · depth ${progress[ply]?.depth ?? 0}` : error ? "Preparation stopped" : "Preparation finished ahead of this position"}</p>}
    {error && <p className="error" role="alert">{error}</p>}
    {line && <button onClick={() => { setPaused(value => !value); if (error) { setPaused(false); setRetry(value => value + 1); } }}>{error ? "Retry prep" : paused ? "Resume prep" : "Pause prep"}</button>}
    {result?.comparison && <aside className="opening-disagreement" aria-label="Book and engine disagreement"><strong>{result.comparison.difference ? `Book move; engine prefers another choice by ${result.comparison.difference}.` : "Book move differs from the engine’s first choice; no measured loss across these searches."}</strong><PrepText narration={result.comparison.book} orientation={orientation} /><PrepText narration={result.comparison.best} orientation={orientation} /></aside>}
    {result?.sections.map((section, index) => <article key={`${ply}-${index}`}><h3>{section.title}</h3><p className="opening-evaluation">{section.evaluation}</p><PrepText narration={section} orientation={orientation} /></article>)}
    {!result && line && <p>Deep prep runs one search at a time. You can browse and step while it works. Completed positions are saved in SQLite for future visits.</p>}
  </section>;
  const strip = (color: "w" | "b") => <PlayerStrip color={color} name={color === "w" ? "White" : "Black"} toMove={frame.turn === color} detail={frame.turn === color ? "to move" : ""} />;
  const cells = cellsFrom(START_FEN, line?.sans ?? []).map(cell => ({ ...cell, glyph: results[cell.ply - 1] ? ` · d${results[cell.ply - 1]!.analysis.depth}` : analyses[cell.ply - 1] ? ` · d${analyses[cell.ply - 1]!.depth}…` : "", srText: results[cell.ply - 1] ? `prepared to depth ${results[cell.ply - 1]!.analysis.depth}` : progress[cell.ply - 1] ? `${progress[cell.ply - 1]!.stage}, depth ${progress[cell.ply - 1]!.depth}` : "not prepared yet" }));
  return <BoardFrame page="openings" title="Openings" label="Opening preparation board" openTab={openTab} onOpenTab={setOpenTab}
    top={strip(orientation === "w" ? "b" : "w")} bottom={strip(orientation)}
    evalBar={<EvalBar score={currentAnalysis?.score ?? null} orientation={orientation} loading={busy && !currentAnalysis} />}
    board={<Board board={frame.board} orientation={orientation} legalMoves={[]} turn={frame.turn} interactive={false} onMove={() => {}} {...(frame.lastMove ? { lastMove: frame.lastMove } : {})} prefs={{ sounds: false }} />}
    tools={<><EngineHeader label="Evaluation for White" score={currentAnalysis?.score ?? null} depth={currentAnalysis?.depth ?? progress[ply]?.depth ?? null} status={paused ? "paused" : busy ? progress[ply]?.stage ?? "preparing" : "prep"} /><div className="opening-selected"><strong>{line ? `${line.eco} · ${line.name}` : "Opening preparation"}</strong><p>{settings.prepMovetime ? `${settings.prepMovetime} ms per position` : `Depth ${settings.prepDepth}`} · {settings.multipv} engine lines</p><button onClick={() => setOpenTab("browse")}>Browse openings</button></div><MoveTable moves={cells} selectedPly={ply} onSelect={go} label="Opening moves" empty="Search by name or ECO, or follow the book tree." /></>}
    tabs={[{ id: "browse", label: "Browse", content: browse }, { id: "explain", label: "Walkthrough", content: walkthrough }, { id: "prep", label: "Prep settings", content: <section className="panel"><h2>Deep prep settings</h2><p>Default: depth 30. A time budget limits each search instead of requiring that depth. Completed results are stored by normalized FEN and search settings. Only the selected line is prepared.</p><a href="#/settings">Change prep depth, time budget and candidate count in Settings</a></section> }]}
    controls={<ControlBar nav={{ first: () => go(0), prev: () => go(ply - 1), next: () => go(ply + 1), last: () => go(line?.uci.length ?? 0), canPrev: ply > 0, canNext: ply < (line?.uci.length ?? 0) }} onFlip={() => setFlipped(value => !value)} menu={<><button onClick={() => setPaused(value => !value)}>{paused ? "Resume prep" : "Pause prep"}</button><a href="#/settings">Settings</a></>} />} />;
}
