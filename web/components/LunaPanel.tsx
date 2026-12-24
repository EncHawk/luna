import { Icon } from "./Icon";
import "./NarrationPanel.css";
import "./LunaPanel.css";
import { useEffect, useRef, useState, type FormEvent } from "react";
import type { Color, MoveRef } from "../../shared/types";
import type { LunaCheck, LunaEvent, LunaTurn } from "../../shared/luna";
import { readSse } from "../api/stream";
import { useSettingsStore } from "../state/settings";
import { MoveRefDelegate } from "./board/MoveRefDelegate";
import { MoveText } from "./MoveText";
import type { LunaTopic } from "./lunaTopics";

interface Message { role: "user" | "assistant" | "note"; text: string; moveRefs: MoveRef[]; check?: LunaCheck; streaming?: boolean; tools?: { label: string; notLegal?: { move: string; reason: string } | undefined }[] }
interface Props { fen: string | undefined; lastMove?: { fenBefore: string; uci: string } | undefined; orientation: Color; disabled?: boolean; title?: string;
  /** What this page asks first, such as the move just played; X and the board badge ask it too. */
  topic?: LunaTopic | undefined; suggestions?: readonly string[] }

const SUGGESTIONS = ["What's the plan here?", "Why is the best move best?", "What is threatened?", "What should I avoid?"];
const REPEAT_NOTE = "Luna has nothing new to add to that beyond its answer above. Name a move, like “what if Nf6?”, and Luna will look at the position it leads to.";

/** The conversation as the server takes it: alternating turns ending with the new question. Notes, and
 *  questions that got no answer from Luna, are left out so every turn the model sees is a real exchange. */
export function lunaHistory(messages: readonly Message[], question: string): LunaTurn[] {
  const turns: LunaTurn[] = [];
  for (const m of messages) {
    if (m.role === "note" || m.streaming || !m.text) continue;
    const turn: LunaTurn = { role: m.role, content: m.text };
    if (turns.at(-1)?.role === m.role) turns[turns.length - 1] = turn; else turns.push(turn);
  }
  if (turns.at(-1)?.role === "user") turns.pop();
  turns.push({ role: "user", content: question });
  return turns.slice(-24);
}

/**
 * Talk to Luna, the fine-tuned Insights model, about the position on the board. Every word here is
 * Luna's; the server checks each answer against the engine brief, and every move Luna names opens
 * the hover mini-board for that line.
 */
export function LunaPanel({ fen, lastMove, orientation, disabled = false, title = "Luna", topic, suggestions = SUGGESTIONS }: Props) {
  const settings = useSettingsStore(s => s.settings);
  const [messages, setMessages] = useState<Message[]>([]);
  const [status, setStatus] = useState(""), [error, setError] = useState(""), [brief, setBrief] = useState("");
  const [draft, setDraft] = useState("");
  // Set while the conversation is about another position than the board's: a played move is judged from before it.
  const [at, setAt] = useState<LunaTopic["at"]>(undefined);
  const pending = useRef<AbortController | null>(null), client = useRef(crypto.randomUUID()), log = useRef<HTMLDivElement>(null);
  const stop = () => { pending.current?.abort(); pending.current = null; setStatus(""); setMessages(m => m.filter(x => !x.streaming || x.text)); };
  // A new position is a new conversation.
  const clear = () => { stop(); setMessages([]); setError(""); setBrief(""); setAt(undefined); };
  useEffect(() => { clear(); return stop; }, [fen, lastMove?.uci, lastMove?.fenBefore, settings.humanRating]);
  useEffect(() => { log.current?.scrollTo({ top: log.current.scrollHeight }); }, [messages, status]);

  /** Streams one Luna answer into a new assistant message; resolves to it (or null when stopped). */
  const ask = async (history: LunaTurn[], controller: AbortController, about: LunaTopic["at"]): Promise<Message | null> => {
    const target = about ?? { fen, lastMove };
    const response = await fetch("/api/luna", { method: "POST", signal: controller.signal, headers: { "Content-Type": "application/json", "x-luna-client": client.current },
      body: JSON.stringify({ fen: target.fen, ...(target.lastMove ? { lastMove: target.lastMove } : {}), rating: settings.humanRating, history }) });
    if (!response.ok) { const body = await response.json().catch(() => ({})); throw new Error(body.error?.message ?? "Luna is unavailable"); }
    setMessages(m => [...m, { role: "assistant", text: "", moveRefs: [], streaming: true }]);
    const patch = (next: Partial<Message>) => setMessages(m => m.map((x, i) => i === m.length - 1 ? { ...x, ...next } : x));
    for await (const item of readSse(response)) {
      if (pending.current !== controller) return null;
      const data = JSON.parse(item.data);
      if (item.event === "error") throw new Error(data.error?.message ?? "Luna is unavailable");
      const event = { event: item.event, data } as LunaEvent;
      if (event.event === "status") setStatus(event.data.message ?? event.data.state);
      // A question about other moves is answered from the position they reach; keep the header on the board's position.
      // Each engine check Luna made for this answer, shown above it.
      if (event.event === "tool") { const tool = event.data; setMessages(m => m.map((x, i) => i === m.length - 1 ? { ...x, tools: [...(x.tools ?? []), tool] } : x)); }
      if (event.event === "brief") setBrief(`${event.data.assessment} · best ${event.data.best}`);
      if (event.event === "retry") patch({ text: "" });
      if (event.event === "token") { setStatus(""); setMessages(m => m.map((x, i) => i === m.length - 1 ? { ...x, text: x.text + event.data.text } : x)); }
      if (event.event === "done") {
        // A reply that only repeats an earlier answer is not shown a second time.
        if (event.data.repeat) { const note: Message = { role: "note", text: REPEAT_NOTE, moveRefs: [] }; setMessages(m => m.map((x, i) => i === m.length - 1 ? note : x)); return note; }
        const done: Message = { role: "assistant", text: event.data.text, check: event.data.check, moveRefs: event.data.moveRefs.map(r => ({ ...r, id: `${Date.now().toString(36)}-${r.id}` })) };
        patch({ ...done, streaming: false }); return done;
      }
    }
    throw new Error("Luna stopped before finishing");
  };

  const run = async (question?: string, about = at) => {
    if (!fen || disabled || pending.current) return;
    const controller = new AbortController(); pending.current = controller; setError("");
    try {
      // One answer per message: the player's question appears first and Luna answers it once. A first
      // question with nothing before it is answered with Luna's insight (the server decides).
      if (!question) { if (!messages.length) await ask([], controller, about); return; }
      // A question about another position starts its own conversation.
      const previous = about?.fen === at?.fen ? messages : [];
      setAt(about); if (!previous.length) setBrief("");
      setMessages([...previous, { role: "user", text: question, moveRefs: [] }]);
      await ask(lunaHistory(previous, question), controller, about);
    } catch (e) {
      if (!controller.signal.aborted && pending.current === controller) { setError(e instanceof Error ? e.message : "Luna is unavailable"); setMessages(m => m.filter(x => !x.streaming)); }
    } finally { if (pending.current === controller) { pending.current = null; setStatus(""); } }
  };
  const submit = (e: FormEvent) => { e.preventDefault(); const q = draft.trim(); if (!q) return; setDraft(""); void run(q); };
  const busy = !!pending.current || !!status;
  const unavailable = !fen || disabled;
  const asked = !!topic && messages.some(m => m.role === "user" && m.text === topic.question);
  const askTopic = topic && !asked ? () => void run(topic.question, topic.at) : undefined;
  const explainPosition = !messages.length ? () => void run(undefined, undefined) : undefined;
  const refs = messages.flatMap(m => m.moveRefs);
  return <section className="panel luna-panel" aria-label="Talk to Luna">
    <MoveRefDelegate moveRefs={refs} orientation={orientation} className="luna-delegate">
      <div className="panel-heading"><h2><Icon name="luna" />{title}</h2>{brief && <span className="luna-brief" title="What Luna was told about this position">{at ? "Before the move · " : ""}{brief}</span>}
        <span className="luna-actions">{busy ? <button className="small" onClick={stop}>Stop</button> : <>
          {messages.length > 0 && <button className="small" onClick={clear}>New chat</button>}
          {askTopic ? <button className="small" data-explain-action="" aria-keyshortcuts="X" disabled={unavailable} onClick={askTopic}>{topic!.label}</button>
            : explainPosition && <button className="small" data-explain-action="" aria-keyshortcuts="X" disabled={unavailable} onClick={explainPosition}>Explain this position</button>}
        </>}</span>
      </div>
      <div className="luna-log" ref={log} aria-live="polite">
        {!messages.length && !busy && <p className="luna-empty">{unavailable ? "Luna is waiting for a position." : "Ask Luna what is going on. Point at any move Luna names to see it on a mini-board."}</p>}
        {messages.map((m, i) => <div key={i} className={`luna-msg luna-${m.role}`}>
          {m.tools?.map((t, j) => <span key={j} className="luna-focus">{t.label ? `Checked ${t.label}` : "Checked the position"}{t.notLegal ? ` · ${t.notLegal.move}: ${t.notLegal.reason}` : ""}</span>)}
          <p><MoveText text={m.text} moveRefs={m.streaming ? [] : m.moveRefs} />{m.streaming && <span className="luna-caret" aria-hidden="true">▍</span>}</p>
          {m.role === "assistant" && m.check && !m.streaming && <span className={m.check.ok ? "luna-check ok" : "luna-check warn"} title={m.check.reasons.join("\n") || "Every move, square, piece placement and evaluation claim matches the engine. The reasoning between them is Luna's own and is not verified."}><Icon name={m.check.ok ? "check" : "warning"} />{m.check.ok ? "moves verified" : `${m.check.reasons.length} unverified`}</span>}
        </div>)}
        {status && <p className="luna-status" role="status">{status}</p>}
        {error && <p className="error" role="alert">{error}</p>}
      </div>
      {!messages.length && !busy && !unavailable && <div className="luna-suggestions">{askTopic && explainPosition && <button className="small" onClick={explainPosition}>Explain this position</button>}{suggestions.map(s => <button key={s} className="small" onClick={() => void run(s)}>{s}</button>)}</div>}
      <form className="luna-ask" onSubmit={submit}>
        <input aria-label="Ask Luna about this position" placeholder="Ask Luna about this position…" value={draft} maxLength={500} disabled={unavailable} onChange={e => setDraft(e.target.value)} />
        <button type="submit" disabled={unavailable || busy || !draft.trim()}><Icon name="send" />Ask</button>
      </form>
    </MoveRefDelegate>
  </section>;
}
