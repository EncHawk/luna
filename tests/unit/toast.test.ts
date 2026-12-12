import { expect, test } from "bun:test";
import type { Timers } from "../../web/components/board/preview/controller";
import { createToastStore, TOAST_MAX, TOAST_MS, type ToastItem } from "../../web/components/Toast";

function clock() {
  let now = 0, next = 1; const jobs = new Map<number, { at: number; fn: () => void }>();
  const timers: Timers = { set: (fn, ms) => { const id = next++; jobs.set(id, { at: now + ms, fn }); return id; }, clear: id => { jobs.delete(id as number); } };
  return { timers, advance(ms: number) { const end = now + ms; for (;;) { const due = [...jobs.entries()].filter(([, job]) => job.at <= end).sort((a, b) => a[1].at - b[1].at)[0]; if (!due) break; jobs.delete(due[0]); now = due[1].at; due[1].fn(); } now = end; }, pending: () => jobs.size };
}
const setup = () => { const time = clock(), seen: ToastItem[][] = [], store = createToastStore({ onChange: items => seen.push(items), timers: time.timers }); return { time, seen, store }; };

test("info toasts stack and auto-dismiss after ~3 s; manual dismiss works", () => {
  const { time, store } = setup();
  const a = store.show("Chapter saved locally."); time.advance(1000); store.show("Stopped. Completed work remains saved locally.");
  expect(store.items().map(item => item.message)).toEqual(["Chapter saved locally.", "Stopped. Completed work remains saved locally."]);
  time.advance(TOAST_MS - 1000 - 1); expect(store.items()).toHaveLength(2); time.advance(1); expect(store.items().map(item => item.message)).toEqual(["Stopped. Completed work remains saved locally."]);
  store.dismiss(a); store.dismiss(store.items()[0]!.id); expect(store.items()).toHaveLength(0); expect(time.pending()).toBe(0);
});
test("errors are sticky until dismissed, and kept when the stack overflows", () => {
  const { time, store } = setup();
  const error = store.show("Engine unavailable", "error"); time.advance(60_000); expect(store.items()).toHaveLength(1);
  for (let index = 0; index < TOAST_MAX + 2; index++) store.show(`note ${index}`);
  expect(store.items()).toHaveLength(TOAST_MAX); expect(store.items().some(item => item.id === error)).toBe(true);
  store.dismiss(error); expect(store.items().some(item => item.kind === "error")).toBe(false);
});
test("a repeated message restarts its timer instead of stacking duplicates (autosave)", () => {
  const { time, store } = setup();
  const first = store.show("Chapter saved locally."); time.advance(2000); const again = store.show("Chapter saved locally.");
  expect(again).toBe(first); expect(store.items()).toHaveLength(1); time.advance(2000); expect(store.items()).toHaveLength(1); time.advance(1000); expect(store.items()).toHaveLength(0);
  expect(store.show("same text", "error")).not.toBe(store.show("same text", "info"));
});
test("dispose clears timers so nothing fires after unmount", () => {
  const { time, store, seen } = setup(); store.show("a"); const count = seen.length; store.dispose(); time.advance(10_000); expect(time.pending()).toBe(0); expect(seen).toHaveLength(count);
});

const read = (path: string) => Bun.file(new URL(`../../${path}`, import.meta.url)).text();
test("toast region is fixed, portalled, polite/assertive, reduced-motion aware and phone-sized", async () => {
  const [css, source] = await Promise.all([read("web/components/Toast.css"), read("web/components/Toast.tsx")]);
  expect(css).toMatch(/\.toast-region\s*\{[^}]*position: fixed/); expect(css).toContain("pointer-events: none"); expect(css).toContain("@media (prefers-reduced-motion: reduce)"); expect(css).toMatch(/max-width: 480px/);
  expect(css).toMatch(/width: min\(360px, calc\(100vw - 24px\)\)/);
  expect(source).toContain("createPortal"); expect(source).toContain('role="status" aria-live="polite"'); expect(source).toContain('role="alert" aria-live="assertive"'); expect(source).toContain("Dismiss notification");
});
test("Prep Studio sends transient messages to toasts and keeps a fixed-height status strip; notices float out of flow", async () => {
  const [page, openings, frame, board] = await Promise.all([read("web/pages/OpeningsPage.tsx"), read("web/styles/openings.css"), read("web/styles/frame.css"), read("web/components/frame/BoardFrame.tsx")]);
  expect(page).toContain("<ToastRegion"); expect(page).not.toMatch(/useState\(""\)[^;]*\[notice/); expect(page).not.toContain("notice={<div className=\"prep-status\"");
  expect(page).toContain('toasts.error(message)'); expect(page).toContain('toasts.info(message)');
  expect(openings).toMatch(/\.prep-status\s*\{[^}]*height: 36px[^}]*overflow: hidden/); expect(openings).not.toMatch(/\.prep-status\s*\{[^}]*max-height/);
  expect(frame).toMatch(/\.frame-notice\s*\{[^}]*position: absolute/); expect(board).toContain('<div className="frame-host">{notice && <div className="frame-notice">{notice}</div>}');
  expect(board).not.toMatch(/^\s*\{notice\}\s*$/m);
});
