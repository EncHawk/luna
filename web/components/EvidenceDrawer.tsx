import type { EvidencePacket, ProbeResult } from "../../shared/types";

export function ThreatSummary({ probe }: { probe: ProbeResult }) {
  return <p>{probe.kind === "before" ? "Opponent’s threat" : "Move’s follow-up"}: {probe.skipped ? `Skipped (${probe.skipped.replaceAll("_", " ")})` : probe.real ? `${probe.threatMove?.san} · ${probe.pvSan?.join(" ")}` : "No qualifying threat"}</p>;
}
export function EvidenceDrawer({ state, disabled, onOpen, onClose }: {
  state: { open: boolean; status: string; packet: EvidencePacket | null; error: string | null };
  disabled: boolean; onOpen: () => void; onClose: () => void;
}) {
  const packet = state.packet;
  return <section className="panel evidence-panel" aria-label="Position evidence">
    <div className="panel-heading"><h2>Position evidence</h2><button aria-expanded={state.open} aria-controls="evidence-drawer" disabled={disabled && !state.open} onClick={state.open ? onClose : onOpen}>{state.open ? "Hide evidence" : "Show evidence"}</button></div>
    {state.open && <div id="evidence-drawer" role="region" aria-label="Evidence packet">
      {state.status === "loading" && <p role="status">Computing facts and threat probes…</p>}
      {state.error && <p className="error" role="alert">{state.error} <button onClick={onOpen}>Retry evidence</button></p>}
      {packet && <>
        <p className="muted">{packet.position.phase} · Depth {packet.meta.depth} · {packet.meta.engine}</p>
        <ThreatSummary probe={packet.threats.threatBefore} /><ThreatSummary probe={packet.threats.threatAfter} />
        {(["w", "b"] as const).map(side => <div key={side}><h3>{side === "w" ? "White" : "Black"} facts</h3><ol className="evidence-facts">{packet.facts[side].map(f => <li key={f.id}><span className="fact-kind">{f.type.replaceAll("_", " ")}</span> {f.text}<small> {f.id} · salience {f.salience}</small></li>)}</ol></div>)}
        <details><summary>Raw evidence packet</summary><pre tabIndex={0}>{JSON.stringify(packet, null, 2)}</pre></details>
      </>}
    </div>}
  </section>;
}
