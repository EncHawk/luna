import { forwardRef, useEffect, useImperativeHandle, useRef, type ReactNode } from "react";
import type { Color } from "../../../shared/types";
import type { MoveAnchor, MoveRef } from "./moveHover";
import { MovePreviewProvider, useOptionalMovePreview, usePreviewTriggers, type PreviewTarget } from "./preview";
export type { MoveAnchor, MoveRef } from "./moveHover";

export interface MoveRefHandle {
  play: (ref: MoveRef, anchor?: MoveAnchor | Element) => void;
  hide: () => void;
}
interface Props { moveRefs: readonly MoveRef[]; orientation: Color; children: ReactNode; className?: string }
const targetOf = (ref: MoveRef, orientation: Color): PreviewTarget => ({ fenBefore: ref.fenBefore, line: ref.line, role: ref.role, orientation });

/**
 * Wrap any explanation/chips/evidence container; nested data-move-ref tokens share one popup.
 * A thin adapter over the shared preview API: inside a page-level `MovePreviewProvider` it joins that
 * popup, otherwise it supplies its own.
 */
export const MoveRefDelegate = forwardRef<MoveRefHandle, Props>(function MoveRefDelegate(props, handle) {
  const inherited = useOptionalMovePreview();
  const inner = <Delegate {...props} ref={handle} />;
  return inherited ? inner : <MovePreviewProvider orientation={props.orientation}>{inner}</MovePreviewProvider>;
});

const Delegate = forwardRef<MoveRefHandle, Props>(function Delegate({ moveRefs, orientation, children, className }, handle) {
  const root = useRef<HTMLDivElement>(null);
  const triggers = usePreviewTriggers()!;
  const refFor = (token: Element | null) => token ? moveRefs.find(ref => ref.id === token.getAttribute("data-move-ref")) : undefined;
  const tokenAt = (target: EventTarget | null) => {
    const token = target instanceof Element ? target.closest("[data-move-ref]") : null;
    return token && root.current?.contains(token) ? token : null;
  };
  const owner = (ref: MoveRef) => `ref:${ref.id}`;
  useImperativeHandle(handle, () => ({
    play(ref, anchor) {
      const token = [...(root.current?.querySelectorAll("[data-move-ref]") ?? [])].find(element => element.getAttribute("data-move-ref") === ref.id);
      const target = anchor ?? token ?? root.current;
      if (!target) return;
      triggers.open(owner(ref), targetOf(ref, orientation), target instanceof Element ? target.getBoundingClientRect() : target, target instanceof Element ? target : (token ?? undefined));
    },
    hide: () => triggers.hide(),
  }));
  useEffect(() => {
    triggers.hide();
    // Make plain prose tokens keyboard-reachable, while preserving authored tab order.
    const added = new Set<Element>();
    const update = () => root.current?.querySelectorAll("[data-move-ref]").forEach(token => {
      if (!token.hasAttribute("tabindex") && !token.matches("button, a[href], input, select, textarea")) { token.setAttribute("tabindex", "0"); added.add(token); }
    });
    update();
    const observer = new MutationObserver(update);
    if (root.current) observer.observe(root.current, { childList: true, subtree: true });
    return () => { observer.disconnect(); added.forEach(token => token.removeAttribute("tabindex")); };
  }, [moveRefs]);
  const enter = (event: React.PointerEvent) => {
    const token = tokenAt(event.target), ref = refFor(token);
    if (token && ref && !token.contains(event.relatedTarget as Node | null)) triggers.hoverIn(owner(ref), targetOf(ref, orientation), token, event);
  };
  return <div ref={root} className={className}
    onPointerOver={enter}
    onPointerMove={event => { const token = tokenAt(event.target), ref = refFor(token); if (token && ref) { triggers.hoverMove(owner(ref), token, event); triggers.pressMove(event); } }}
    onPointerOut={event => { const token = tokenAt(event.target), ref = refFor(token); if (token && ref && !token.contains(event.relatedTarget as Node | null)) triggers.hoverOut(owner(ref), event); }}
    onPointerDown={event => { const token = tokenAt(event.target), ref = refFor(token); if (token && ref) triggers.pressStart(owner(ref), targetOf(ref, orientation), token, event); }}
    onPointerUp={triggers.pressEnd} onPointerCancel={triggers.pressEnd}
    onClickCapture={event => { if (tokenAt(event.target) && triggers.swallowClick()) { event.preventDefault(); event.stopPropagation(); } }}
    onFocus={event => { const token = tokenAt(event.target), ref = refFor(token); if (token && ref) triggers.focusIn(owner(ref), targetOf(ref, orientation), token); }}
    onBlur={event => { const token = tokenAt(event.target), ref = refFor(token); if (token && ref && !token.contains(event.relatedTarget as Node | null)) triggers.focusOut(owner(ref)); }}>
    {children}
  </div>;
});
