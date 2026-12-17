import { useEffect, useId, useMemo, useRef, type ElementType, type HTMLAttributes, type ReactNode } from "react";
import { createLongPress, type LongPress } from "./controller";
import { useOptionalMovePreview } from "./MovePreviewProvider";
import type { PreviewAnchor, PreviewTarget } from "./types";

type PointerLike = { clientX: number; clientY: number; pointerType?: string };
const anchorOf = (element: Element, event?: PointerLike) => event ? { x: event.clientX, y: event.clientY, rect: element.getBoundingClientRect() } : element.getBoundingClientRect();
const keyboardFocus = (element: Element) => { try { return element.matches(":focus-visible"); } catch { return true; } };

/** Imperative trigger wiring for lists that delegate events (PvLines). Owners are scoped to this hook instance. */
export interface PreviewTriggers {
  /** Open immediately, e.g. an imperative "play" from a chip click. */
  open(owner: string, target: PreviewTarget, anchor: PreviewAnchor, element?: Element): void;
  hoverIn(owner: string, target: PreviewTarget, element: Element, event: PointerLike): void;
  hoverMove(owner: string, element: Element, event: PointerLike): void;
  hoverOut(owner: string, event?: PointerLike): void;
  focusIn(owner: string, target: PreviewTarget, element: Element): void;
  focusOut(owner: string): void;
  pressStart(owner: string, target: PreviewTarget, element: Element, event: PointerLike): void;
  pressMove(event: PointerLike): void;
  pressEnd(): void;
  /** True (once) when the click that follows a long-press should be swallowed. */
  swallowClick(): boolean;
  hide(): void;
}
/** `null` when no provider is mounted (previews are then simply absent). */
export function usePreviewTriggers(): PreviewTriggers | null {
  const api = useOptionalMovePreview(), scope = useId(), press = useRef<LongPress>();
  press.current ??= createLongPress();
  useEffect(() => () => { press.current?.cancel(); api?.hide(`${scope}|`); }, [api, scope]);
  return useMemo(() => !api ? null : {
    open(owner, target, anchor, element) { api.show(target, anchor, { owner: `${scope}|${owner}`, immediate: true, ...(element ? { element } : {}) }); },
    hoverIn(owner, target, element, event) { if (event.pointerType !== "touch") api.show(target, anchorOf(element, event), { owner: `${scope}|${owner}`, element }); },
    hoverMove(owner, element, event) { if (event.pointerType !== "touch") api.move(`${scope}|${owner}`, anchorOf(element, event)); },
    // Touch has no hover: a finger lifting after a long-press must not start the hide grace.
    hoverOut(owner, event) { if (event?.pointerType !== "touch") api.leave(`${scope}|${owner}`); },
    focusIn(owner, target, element) { if (keyboardFocus(element)) api.show(target, element, { owner: `${scope}|${owner}`, immediate: true }); },
    focusOut(owner) { api.leave(`${scope}|${owner}`); },
    pressStart(owner, target, element, event) {
      if (event.pointerType !== "touch") return;
      press.current!.start(event.clientX, event.clientY, () => api.show(target, anchorOf(element), { owner: `${scope}|${owner}`, element, immediate: true }));
    },
    pressMove(event) { if (event.pointerType === "touch") press.current!.moved(event.clientX, event.clientY); },
    pressEnd() { press.current!.cancel(); },
    swallowClick() { return press.current!.consumeFired(); },
    hide() { api.hide(`${scope}|`); },
  }, [api, scope]);
}

export interface PreviewMoveProps extends Omit<HTMLAttributes<HTMLElement>, "children"> {
  /** Either a ready-made `target`, or `fenBefore` + `line` (UCI follow-up from that position). */
  target?: PreviewTarget;
  fenBefore?: string;
  line?: readonly string[];
  role?: PreviewTarget["role"]; label?: string; evalLabel?: string; maxPlies?: number;
  as?: "button" | "span";
  children: ReactNode;
}
/**
 * Drop-in wrapper: hover (after the intent delay), keyboard focus, touch long-press and Escape all open the
 * shared popup. Without a provider it renders its children unchanged.
 */
export function PreviewMove({ target: given, fenBefore = "", line = [], role, label, evalLabel, maxPlies, as = "span", children, className, onClickCapture, ...rest }: PreviewMoveProps) {
  const triggers = usePreviewTriggers();
  const Tag = as as ElementType;
  const target = (): PreviewTarget => given ?? ({ fenBefore, line, ...(role ? { role } : {}), ...(label ? { label } : {}), ...(evalLabel ? { evalLabel } : {}), ...(maxPlies ? { maxPlies } : {}) });
  const classes = ["preview-trigger", className].filter(Boolean).join(" ");
  if (!triggers) return <Tag className={className} {...(as === "button" ? { type: "button" } : {})} {...rest}>{children}</Tag>;
  return <Tag className={classes} {...(as === "button" ? { type: "button" } : { tabIndex: 0 })} {...rest}
    onPointerEnter={(e: React.PointerEvent<HTMLElement>) => triggers.hoverIn("self", target(), e.currentTarget, e)}
    onPointerMove={(e: React.PointerEvent<HTMLElement>) => { triggers.hoverMove("self", e.currentTarget, e); triggers.pressMove(e); }}
    onPointerLeave={(e: React.PointerEvent<HTMLElement>) => triggers.hoverOut("self", e)}
    onFocus={(e: React.FocusEvent<HTMLElement>) => triggers.focusIn("self", target(), e.currentTarget)}
    onBlur={() => triggers.focusOut("self")}
    onPointerDown={(e: React.PointerEvent<HTMLElement>) => triggers.pressStart("self", target(), e.currentTarget, e)}
    onPointerUp={triggers.pressEnd} onPointerCancel={triggers.pressEnd}
    onContextMenu={(e: React.MouseEvent) => { if (triggers.swallowClick()) e.preventDefault(); }}
    onClickCapture={(e: React.MouseEvent<HTMLElement>) => { if (triggers.swallowClick()) { e.preventDefault(); e.stopPropagation(); } else onClickCapture?.(e); }}>{children}</Tag>;
}
