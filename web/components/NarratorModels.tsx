import { useEffect, useRef, useState } from "react";
import type { DownloadStatus, HubRepo } from "../../shared/model-library";
import { modelsApi, type ModelOverview } from "../api/models";
import { useSettingsStore } from "../state/settings";
const bytes = (n: number) => `${(n / 1024 ** 3).toFixed(2)} GiB (${n.toLocaleString()} bytes)`;
export function NarratorModels() {
  const provider = useSettingsStore(s => s.settings.narratorProvider);
  const [overview, setOverview] = useState<ModelOverview | null>(null), [download, setDownload] = useState<DownloadStatus | null>(null);
  const [error, setError] = useState(""), [message, setMessage] = useState(""), [busy, setBusy] = useState(false);
  const [repo, setRepo] = useState(""), [listing, setListing] = useState<HubRepo | null>(null), [selected, setSelected] = useState(""), [accepted, setAccepted] = useState(false);
  const [localPath, setLocalPath] = useState(""), [importMode, setImportMode] = useState<"reference" | "copy">("reference");
  const [catalogAccept, setCatalogAccept] = useState<string[]>([]);
  const [deleteFile, setDeleteFile] = useState<string | null>(null);
  const lifecycle = useRef<AbortController | null>(null);
  const refresh = async (signal?: AbortSignal) => { const data = await modelsApi.overview(signal); if (!signal?.aborted) { setOverview(data); setDownload(data.download); } };
  useEffect(() => {
    const controller = new AbortController(); lifecycle.current = controller;
    void refresh(controller.signal).catch(e => { if (!controller.signal.aborted) setError(String(e.message ?? e)); });
    void (async () => {
      try {
        for await (const status of modelsApi.progress(controller.signal)) {
          if (controller.signal.aborted) break; setDownload(status);
          if (status.state === "complete") { await refresh(controller.signal); await useSettingsStore.getState().load(); }
        }
      } catch (e) { if (!controller.signal.aborted) setError(`${String(e)}. Refresh to reconnect to progress.`); }
    })();
    return () => { controller.abort(); lifecycle.current = null; };
  }, []);
  const action = async (work: (signal: AbortSignal) => Promise<void>) => {
    const signal = lifecycle.current?.signal; if (!signal || busy) return;
    setBusy(true); setError(""); setMessage("");
    try { await work(signal); if (!signal.aborted) await refresh(signal); }
    catch (e) { if (!signal.aborted) setError(e instanceof Error ? e.message : String(e)); }
    finally { if (!signal.aborted) setBusy(false); }
  };
  const downloading = download && ["downloading", "verifying"].includes(download.state), pending = download && ["downloading", "verifying", "paused", "failed"].includes(download.state);
  return <section className="narrator-models" aria-labelledby="narrator-models-title"><h2 id="narrator-models-title">Narrator models</h2>
    <p>Models run locally. Only listing and installing from Hugging Face use the internet; chess evidence stays on this computer. Any GGUF can be selected, but its architecture and chat template must be supported by your llama-server.</p>
    <p>Models directory: <code>{overview?.directory ?? "Loading…"}</code></p>
    <div className="button-row"><button disabled={busy} onClick={() => void action(async signal => { await refresh(signal); setMessage("Model list refreshed."); })}>Refresh models</button><button disabled={busy} onClick={() => void action(async signal => { const result = await modelsApi.run(signal); if (result.error) setError(`${result.error} Template narration remains available.`); else setMessage(`Narrator ${result.state}.`); })}>Run active model now</button></div>
    {error && <p role="alert" className="error">{error}</p>}{message && <p role="status">{message}</p>}
    <h3>Installed</h3>{overview?.installed.length === 0 && <p>No GGUF files installed. Import an existing file or accept a licence below to install one.</p>}
    <ul className="model-list">{overview?.installed.map(model => <li key={model.file}><h4>{model.name} {model.active && <span>{provider === "llama" ? "· Active" : "· GGUF fallback"}</span>}</h4>
      <p><code>{model.file}</code> · {bytes(model.sizeBytes)}<br />{model.quantization} · architecture {model.architecture} · context {model.contextLength?.toLocaleString() ?? "unknown"} · llama.cpp {model.minLlamaCpp ? `${model.minLlamaCpp}+` : "minimum build unknown"}</p>
      <p>Source: {model.source}<br />Licence: {model.license}<br />SHA-256: {model.hashStatus}{model.sha256 && <><br /><code>{model.sha256}</code></>}</p>
      {model.reference && <p>Reference: <code>{model.path}</code>. Removing this reference keeps the original file.</p>}{model.error && <p role="alert">{model.error}</p>}
      <div className="button-row"><button disabled={busy || Boolean(model.error)} onClick={() => void action(async signal => { await modelsApi.action("/activate", { file: model.file }, signal); await useSettingsStore.getState().load(); setMessage(`${model.name} selected in model mode. It loads lazily on your next explanation, or choose Run active model now.`); })}>Activate {model.name}</button>
        <button disabled={busy || model.active || Boolean(pending)} onClick={() => setDeleteFile(model.file)}>{model.reference ? "Remove reference" : "Delete"}</button></div>
      {deleteFile === model.file && <div role="group" aria-label={`Confirm removal of ${model.name}`}><p>{model.reference ? `Remove the reference to ${model.name}? The original file will stay on disk.` : `Permanently delete ${model.file}? This frees ${bytes(model.sizeBytes)} on disk.`}</p>
        <div className="button-row"><button disabled={busy || model.active || Boolean(pending)} onClick={() => void action(async signal => { await modelsApi.action("/delete", { file: model.file }, signal); setDeleteFile(null); await useSettingsStore.getState().load(); setMessage(model.reference ? "Reference removed." : "Model deleted; disk space freed."); })}>{model.reference ? "Confirm remove reference" : "Confirm delete model"}</button><button disabled={busy} onClick={() => setDeleteFile(null)}>Cancel removal</button></div></div>}
    </li>)}</ul>
    <h3>Download</h3>{download && download.state !== "idle" && <div aria-live="polite"><p>{download.file} · {download.state} · {bytes(download.bytes)} / {bytes(download.total)} · {(download.speed / 1024 ** 2).toFixed(1)} MiB/s · ETA {download.eta === null ? "unknown" : `${Math.ceil(download.eta)} s`}</p><progress aria-label="Model download" value={download.bytes} max={Math.max(1, download.total)} />{download.error && <p role="alert" className="error">{download.error}</p>}
      <div className="button-row"><button disabled={busy || !downloading} onClick={() => void action(async signal => { await modelsApi.action("/download/pause", {}, signal); })}>Pause</button><button disabled={busy || !["paused", "failed"].includes(download.state)} onClick={() => void action(async signal => { await modelsApi.action("/download/resume", {}, signal); })}>Resume</button><button disabled={busy || !pending} onClick={() => void action(async signal => { await modelsApi.action("/download/cancel", {}, signal); setMessage("Download cancelled; partial file removed."); })}>Cancel download</button></div></div>}
    <p>One download at a time. Installs require the file’s size plus 1 GiB free space. Pause keeps the partial file; cancel removes it. Closing Settings keeps a download running; shutting down the app pauses it.</p>
    <h3>Curated catalog</h3><ul className="model-list">{overview?.catalog.map(model => <li key={model.file}><strong>{model.name}</strong><p>{model.file} · {bytes(model.sizeBytes)} · {model.quantization}<br />Licence: {model.license} · llama.cpp {model.minLlamaCpp}+ · pinned SHA-256</p>
      <a href={model.url.split("/resolve/")[0]} target="_blank" rel="noreferrer">Review model and licence</a>
      <label className="checkbox-label"><input type="checkbox" checked={catalogAccept.includes(model.file)} onChange={e => setCatalogAccept(previous => e.target.checked ? [...previous, model.file] : previous.filter(f => f !== model.file))} />I accept the licence for {model.name}</label>
      <button disabled={busy || Boolean(pending) || !catalogAccept.includes(model.file) || overview.installed.some(m => m.file === model.file)} onClick={() => void action(async signal => { await modelsApi.action("/install", { source: "catalog", file: model.file, acceptLicense: true }, signal); setCatalogAccept(previous => previous.filter(f => f !== model.file)); })}>Install {model.name}</button>
    </li>)}</ul>
    <h3>Install from Hugging Face</h3><form onSubmit={event => { event.preventDefault(); void action(async signal => { const result = await modelsApi.hub(repo, signal); setListing(result); setSelected(""); setAccepted(false); }); }}><label>Repository id or URL<input value={repo} onChange={e => { setRepo(e.target.value); setListing(null); setAccepted(false); }} placeholder="owner/repository" required /></label><button disabled={busy}>List GGUF files</button></form>
    {listing && <div><p><a href={listing.url} target="_blank" rel="noreferrer">Review {listing.repo} and its licence</a> · {listing.license}<br />Pinned revision: <code>{listing.revision}</code></p>
      <label>GGUF file<select value={selected} onChange={e => { setSelected(e.target.value); setAccepted(false); }}><option value="">Choose a file</option>{listing.files.map(file => <option key={file.path} value={file.path}>{file.path} · {bytes(file.sizeBytes)} · {file.sha256 ? "HF LFS SHA-256" : "unverified source"}</option>)}</select></label>{!listing.files.length && <p>No sized GGUF files found in this repository.</p>}
      <label className="checkbox-label"><input type="checkbox" checked={accepted} disabled={!selected} onChange={e => setAccepted(e.target.checked)} />I accept {listing.license} for {selected || "the selected model"}</label>
      <button disabled={busy || Boolean(pending) || !selected || !accepted} onClick={() => void action(async signal => { await modelsApi.action("/install", { source: "hf", repo: listing.repo, revision: listing.revision, path: selected, acceptLicense: true }, signal); setAccepted(false); })}>Install selected GGUF</button></div>}
    <h3>Ollama · Gemma 4 E2B</h3><p>{overview?.ollama?.available ? "Installed in local Ollama; thinking is disabled and context is at least 8192 tokens." : "Not found in local Ollama. The existing GGUF/template fallback remains available."}</p><button disabled={busy || !overview?.ollama?.available} onClick={() => void action(async () => { await useSettingsStore.getState().save({ narratorProvider: "ollama", narratorMode: "model" }); })}>Use Ollama Gemma E2B</button>
    <h3>Import a local GGUF</h3><form onSubmit={event => { event.preventDefault(); void action(async signal => { await modelsApi.action("/import", { path: localPath, mode: importMode }, signal); await useSettingsStore.getState().load(); setMessage("Local model imported. Activate it from the installed list."); }); }}><label>Absolute .gguf path<input value={localPath} onChange={e => setLocalPath(e.target.value)} placeholder="/absolute/path/model.gguf" required /></label><label>Import method<select value={importMode} onChange={e => setImportMode(e.target.value as "reference" | "copy")}><option value="reference">Reference · use the existing file without extra disk space</option><option value="copy">Copy · duplicate into the models directory</option></select></label><button disabled={busy || Boolean(downloading)}>Import local model</button></form>
  </section>;
}
