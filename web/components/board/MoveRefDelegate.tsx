import { forwardRef, useEffect, useImperativeHandle, useRef, useState, type ReactNode } from "react";
import type { Color } from "../../../shared/types";
import { MoveHoverBoard } from "./MoveHoverBoard";
import type { MoveAnchor, MoveRef } from "./moveHover";
export type { MoveAnchor, MoveRef } from "./moveHover";

export interface MoveRefHandle {
  play: (ref: MoveRef, anchor?: MoveAnchor | Element) => void;
  hide: () => void;
}
interface Props { moveRefs: readonly MoveRef[]; orientation: Color; children: ReactNode; className?: string }

/** Wrap any explanation/chips/evidence container; nested data-move-ref tokens share one popup. */
export const MoveRefDelegate = forwardRef<MoveRefHandle, Props>(function MoveRefDelegate({ moveRefs, orientation, children, className }, handle) {
  const root = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState<{ ref: MoveRef; anchor: MoveAnchor; token?: Element; serial: number } | null>(null);
  const current = useRef(active), serial = useRef(0), focused = useRef<Element | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>();
  const cancelHide = () => { clearTimeout(timer.current); };
  const hide = () => { cancelHide(); current.current = null; setActive(null); };
  const play = (ref: MoveRef, anchor?: MoveAnchor | Element, token?: Element) => {
    cancelHide();
    const tokenForRef = [...(root.current?.querySelectorAll("[data-move-ref]") ?? [])].find(element => element.getAttribute("data-move-ref") === ref.id);
    const target = anchor ?? tokenForRef ?? root.current;
    if (!target) return;
    const location = target instanceof Element ? target.getBoundingClientRect() : target;
    const source = token ?? (target instanceof Element ? target : undefined);
    const next = { ref, anchor: location, ...(source ? { token: source } : {}), serial: ++serial.current };
    current.current = next; setActive(next);
  };
  const later = () => { cancelHide(); timer.current = setTimeout(hide, 140); };
  const tokenAt = (target: EventTarget | null) => {
    const token = target instanceof Element ? target.closest("[data-move-ref]") : null;
    return token && root.current?.contains(token) ? token : null;
  };
  const showToken = (token: Element, anchor: MoveAnchor) => {
    const ref = moveRefs.find(ref => ref.id === token.getAttribute("data-move-ref"));
    if (!ref) return;
    cancelHide();
    if (current.current?.token === token && current.current.ref === ref) {
      const next = { ...current.current, anchor }; current.current = next; setActive(next);
    } else play(ref, anchor, token);
  };
  useImperativeHandle(handle, () => ({ play, hide }));
  useEffect(() => {
    const escape = (e: KeyboardEvent) => { if (e.key === "Escape") hide(); };
    const reposition = () => {
      const value = current.current;
      if (!value?.token) return;
      if (!value.token.isConnected) { hide(); return; }
      const next = { ...value, anchor: value.token.getBoundingClientRect() }; current.current = next; setActive(next);
    };
    window.addEventListener("keydown", escape);
    window.addEventListener("scroll", reposition, true);
    return () => { cancelHide(); window.removeEventListener("keydown", escape); window.removeEventListener("scroll", reposition, true); };
  }, []);
  useEffect(() => {
    hide(); focused.current = null;
    // Make plain prose tokens keyboard-reachable, while preserving authored tab order.
    const added = new Set<Element>();
    const update = () => {
      root.current?.querySelectorAll("[data-move-ref]").forEach(token => {
        if (!token.hasAttribute("tabindex") && !token.matches("button, a[href], input, select, textarea")) { token.setAttribute("tabindex", "0"); added.add(token); }
      });
      if (current.current?.token && !root.current?.contains(current.current.token)) hide();
    };
    update();
    const observer = new MutationObserver(update);
    if (root.current) observer.observe(root.current, { childList: true, subtree: true });
    return () => { observer.disconnect(); added.forEach(token => token.removeAttribute("tabindex")); };
  }, [moveRefs]);
  return <div ref={root} className={className}
    onPointerOver={event => {
      const token = tokenAt(event.target);
      if (token && !token.contains(event.relatedTarget as Node | null)) showToken(token, { x: event.clientX, y: event.clientY, rect: token.getBoundingClientRect() });
    }}
    onPointerMove={event => {
      const token = tokenAt(event.target);
      // Moving over a dismissed token must not reopen it after Escape.
      if (token && current.current?.token === token) showToken(token, { x: event.clientX, y: event.clientY, rect: token.getBoundingClientRect() });
    }}
    onPointerOut={event => {
      const token = tokenAt(event.target);
      if (token && !token.contains(event.relatedTarget as Node | null)) {
        if (focused.current === token && current.current) showToken(token, token.getBoundingClientRect()); else later();
      }
    }}
    onFocus={event => { const token = tokenAt(event.target); if (token) { focused.current = token; showToken(token, token.getBoundingClientRect()); } }}
    onBlur={event => { const token = tokenAt(event.target); if (token && !token.contains(event.relatedTarget as Node | null)) { focused.current = null; later(); } }}>
    {children}
    {active && <MoveHoverBoard key={active.serial} fenBefore={active.ref.fenBefore} line={active.ref.line} lineSan={active.ref.lineSan}
      role={active.ref.role} orientation={orientation} anchor={active.anchor} />}
  </div>;
});
