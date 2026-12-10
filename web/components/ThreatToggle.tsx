import { useEffect, useState } from "react";
import type { ProbeResult } from "../../shared/types";
import { api } from "../api/client";
export function useThreat(fen: string | undefined, enabled: boolean) {
  const [probe, setProbe] = useState<ProbeResult | null>(null), [error, setError] = useState(""), [loading, setLoading] = useState(false);
  useEffect(() => {
    setProbe(null); setError(""); setLoading(false); if (!fen || !enabled) return;
    const controller = new AbortController(); setLoading(true);
    void api.evidence({ fen, depth: 14, multipv: 1 }, controller.signal).then(packet => { if (!controller.signal.aborted) setProbe(packet.threats.threatBefore); }).catch(error => { if (!controller.signal.aborted) setError(error instanceof Error ? error.message : String(error)); }).finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [fen, enabled]);
  return { probe, error, loading };
}
export function ThreatToggle({ enabled, toggle, probe, error, loading }: ReturnType<typeof useThreat> & { enabled: boolean; toggle(): void }) {
  return <section className="panel" aria-label="Opponent threat"><button aria-pressed={enabled} aria-keyshortcuts="T" onClick={toggle}>{enabled ? "Hide threat arrow" : "Show threat arrow"} (T)</button>
    {enabled && <p role="status">{loading ? "Checking opponent threat…" : probe?.real ? `Opponent threatens ${probe.threatMove?.san ?? "a continuation"}. Red arrow on the board.` : probe?.skipped ? `Threat probe skipped: ${probe.skipped.replaceAll("_", " ")}.` : "No concrete opponent threat detected."}</p>}
    {enabled && error && <p className="error" role="alert">{error}</p>}
  </section>;
}
