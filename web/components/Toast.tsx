import { useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { realTimers, type Timers } from "./board/preview/controller";
import "./Toast.css";

/**
 * # Toasts: transient messages that never move the layout
 *
 * `useToasts()` owns the list; `<ToastRegion>` draws it. The region is portalled to `document.body` and is
 * `position: fixed`, so a toast appearing or disappearing cannot change any layout calculation (the board frame
 * sizes itself from its container). Info toasts stack and auto-dismiss after ~3 s, can be dismissed with the ×
 * button, and a repeat of a message already shown only restarts its timer. Errors are sticky until dismissed and
 * are announced assertively (info is `aria-live="polite"`).
 *
 * ```tsx
 * const toasts = useToasts();
 * toasts.info("Chapter saved locally.");  toasts.error("Engine unavailable");
 * return <>{page}<ToastRegion toasts={toasts.toasts} onDismiss={toasts.dismiss} /></>;
 * ```
 */
export interface ToastItem { id: number; message: string; kind: "info" | "error" }
export interface ToastStore { show(message: string, kind?: ToastItem["kind"]): number; dismiss(id: number): void; clear(): void; dispose(): void; items(): ToastItem[] }
export const TOAST_MS = 3000, TOAST_MAX = 4;

/** DOM-free store with an injectable clock, so timing rules are unit-testable. */
export function createToastStore({ onChange, timers = realTimers, ttl = TOAST_MS, max = TOAST_MAX }: { onChange(items: ToastItem[]): void; timers?: Timers; ttl?: number; max?: number }): ToastStore {
  let items: ToastItem[] = [], next = 1;
  const handles = new Map<number, unknown>();
  const emit = () => onChange(items);
  const stop = (id: number) => { if (handles.has(id)) { timers.clear(handles.get(id)); handles.delete(id); } };
  const dismiss = (id: number) => { stop(id); if (items.some(item => item.id === id)) { items = items.filter(item => item.id !== id); emit(); } };
  const arm = (item: ToastItem) => { stop(item.id); if (item.kind === "info") handles.set(item.id, timers.set(() => { handles.delete(item.id); dismiss(item.id); }, ttl)); };
  return {
    show(message, kind = "info") {
      const same = items.find(item => item.message === message && item.kind === kind);
      if (same) { arm(same); return same.id; }
      const item: ToastItem = { id: next++, message, kind };
      items = [...items, item];
      while (items.length > max) { const drop = items.find(entry => entry.kind === "info") ?? items[0]!; stop(drop.id); items = items.filter(entry => entry !== drop); }
      arm(item); emit(); return item.id;
    },
    dismiss,
    clear() { for (const id of [...handles.keys()]) stop(id); items = []; emit(); },
    dispose() { for (const id of [...handles.keys()]) stop(id); items = []; },
    items: () => items,
  };
}

export function useToasts() {
  const [toasts, setToasts] = useState<ToastItem[]>([]), store = useRef<ToastStore>();
  store.current ??= createToastStore({ onChange: setToasts });
  useEffect(() => () => store.current?.dispose(), []);
  const actions = useMemo(() => ({
    show: (message: string, kind: ToastItem["kind"] = "info") => store.current!.show(message, kind),
    info: (message: string) => store.current!.show(message, "info"),
    error: (message: string) => store.current!.show(message, "error"),
    dismiss: (id: number) => store.current!.dismiss(id), clear: () => store.current!.clear(),
  }), []);
  return { toasts, ...actions };
}

export function ToastRegion({ toasts, onDismiss }: { toasts: readonly ToastItem[]; onDismiss(id: number): void }) {
  if (typeof document === "undefined") return null;
  const row = (toast: ToastItem) => <div key={toast.id} className="toast" data-kind={toast.kind}><span className="toast-text">{toast.message}</span>
    <button type="button" className="toast-close" aria-label={`Dismiss notification: ${toast.message}`} onClick={() => onDismiss(toast.id)}>×</button></div>;
  return createPortal(<div className="toast-region">
    <div role="status" aria-live="polite" aria-atomic="false">{toasts.filter(toast => toast.kind === "info").map(row)}</div>
    <div role="alert" aria-live="assertive" aria-atomic="false">{toasts.filter(toast => toast.kind === "error").map(row)}</div>
  </div>, document.body);
}
