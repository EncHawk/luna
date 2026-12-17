import { GRACE_MS, INTENT_MS, LONG_PRESS_MS, type PreviewTarget } from "./types";
import type { MoveAnchor } from "../moveHover";

/** Injectable clock so the timing rules are unit-testable without a DOM. */
export interface Timers { set(fn: () => void, ms: number): unknown; clear(handle: unknown): void }
export const realTimers: Timers = { set: (fn, ms) => setTimeout(fn, ms), clear: handle => clearTimeout(handle as ReturnType<typeof setTimeout>) };

export interface ActivePreview { target: PreviewTarget; anchor: MoveAnchor; owner: string; serial: number; element?: Element }
export interface ControllerOptions { onChange(active: ActivePreview | null): void; timers?: Timers; intentMs?: number; graceMs?: number }
export interface PreviewController {
  /** Hover-intent open; same owner while pending/open only follows the anchor (target stays pinned). */
  show(owner: string, target: PreviewTarget, anchor: MoveAnchor, element?: Element, immediate?: boolean): void;
  /** Reposition without reopening (pointer move, scroll). No-op when `owner` is not the active/pending one. */
  move(owner: string, anchor: MoveAnchor): void;
  /** Trigger left: cancel a pending open, or start the grace timer for an open popup. */
  leave(owner: string): void;
  /** Pointer entered / left the popup itself. */
  popupEnter(): void;
  popupLeave(): void;
  /** Hide now (Escape, outside tap, unmount); optionally only for owners with this prefix. */
  hide(ownerPrefix?: string): void;
  active(): ActivePreview | null;
  dispose(): void;
}

export function createPreviewController({ onChange, timers = realTimers, intentMs = INTENT_MS, graceMs = GRACE_MS }: ControllerOptions): PreviewController {
  let active: ActivePreview | null = null, pending: ActivePreview | null = null, serial = 0;
  let intent: unknown = null, grace: unknown = null;
  const clearIntent = () => { if (intent !== null) timers.clear(intent); intent = null; pending = null; };
  const clearGrace = () => { if (grace !== null) timers.clear(grace); grace = null; };
  const set = (next: ActivePreview | null) => { active = next; onChange(next); };
  const open = (next: ActivePreview) => { clearIntent(); clearGrace(); set(next); };
  const close = () => { clearIntent(); clearGrace(); if (active) set(null); };
  return {
    show(owner, target, anchor, element, immediate) {
      clearGrace();
      if (active?.owner === owner) { set({ ...active, anchor, ...(element ? { element } : {}) }); return; }
      if (pending?.owner === owner) { pending = { ...pending, anchor }; return; }
      clearIntent();
      const next: ActivePreview = { target, anchor, owner, serial: ++serial, ...(element ? { element } : {}) };
      if (immediate) { open(next); return; }
      pending = next;
      intent = timers.set(() => { if (pending) open(pending); }, intentMs);
    },
    move(owner, anchor) {
      if (pending?.owner === owner) pending = { ...pending, anchor };
      else if (active?.owner === owner) { clearGrace(); set({ ...active, anchor }); }
    },
    leave(owner) {
      if (pending?.owner === owner) { clearIntent(); if (active && grace === null) grace = timers.set(() => { grace = null; close(); }, graceMs); }
      if (active?.owner === owner) { clearGrace(); grace = timers.set(() => { grace = null; close(); }, graceMs); }
    },
    popupEnter() { clearGrace(); },
    popupLeave() { if (!active) return; clearGrace(); grace = timers.set(() => { grace = null; close(); }, graceMs); },
    hide(prefix) {
      if (prefix === undefined) { close(); return; }
      if (pending?.owner.startsWith(prefix)) clearIntent();
      if (active?.owner.startsWith(prefix)) close();
    },
    active: () => active,
    dispose() { clearIntent(); clearGrace(); active = null; },
  };
}

/** Touch long-press: fires once after `ms` unless the finger moves more than `slop` px or lifts first. */
export interface LongPress { start(x: number, y: number, fire: () => void): void; moved(x: number, y: number): void; cancel(): void; consumeFired(): boolean }
export function createLongPress(timers: Timers = realTimers, ms = LONG_PRESS_MS, slop = 10): LongPress {
  let handle: unknown = null, origin = { x: 0, y: 0 }, fired = false;
  const cancel = () => { if (handle !== null) timers.clear(handle); handle = null; };
  return {
    start(x, y, fire) { cancel(); fired = false; origin = { x, y }; handle = timers.set(() => { handle = null; fired = true; fire(); }, ms); },
    moved(x, y) { if (handle !== null && Math.hypot(x - origin.x, y - origin.y) > slop) cancel(); },
    cancel,
    /** True once after a long-press fired, so the click that follows can be swallowed. */
    consumeFired() { const value = fired; fired = false; return value; },
  };
}
