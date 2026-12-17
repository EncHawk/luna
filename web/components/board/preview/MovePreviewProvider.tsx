import { createContext, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import type { Color } from "../../../../shared/types";
import { MoveHoverBoard } from "../MoveHoverBoard";
import type { MoveAnchor } from "../moveHover";
import { createPreviewController, type ActivePreview, type PreviewController } from "./controller";
import type { PreviewAnchor, PreviewTarget, ShowOptions } from "./types";

export interface MovePreviewApi {
  /** Show `target` next to `anchor` (after the hover-intent delay unless `opts.immediate`). */
  show(target: PreviewTarget, anchor: PreviewAnchor, opts?: ShowOptions): void;
  /** Hide the popup now. With `ownerPrefix`, only if the open/pending preview belongs to it. */
  hide(ownerPrefix?: string): void;
  /** Low-level: the trigger identified by `owner` went away (starts the hide grace period). */
  leave(owner: string): void;
  /** Low-level: re-anchor an open preview (pointer move) without changing its pinned target. */
  move(owner: string, anchor: PreviewAnchor): void;
}
const Context = createContext<MovePreviewApi | null>(null);
export const useOptionalMovePreview = () => useContext(Context);
/** The page-level preview API. Throws outside a `MovePreviewProvider` so a missing provider is never silent. */
export function useMovePreview(): MovePreviewApi {
  const api = useContext(Context);
  if (!api) throw new Error("useMovePreview must be used inside <MovePreviewProvider>");
  return api;
}
const rectOf = (anchor: PreviewAnchor): MoveAnchor => anchor instanceof Element ? anchor.getBoundingClientRect() : anchor;

/**
 * Owns the ONE popup for everything beneath it. Nested providers are flattened: an inner provider
 * reuses the outer API, so a page never shows two popups.
 */
export function MovePreviewProvider({ orientation, children }: { orientation: Color; children: ReactNode }) {
  const outer = useContext(Context);
  const [active, setActive] = useState<ActivePreview | null>(null);
  const controller = useRef<PreviewController>();
  controller.current ??= createPreviewController({ onChange: setActive });
  const api = useMemo<MovePreviewApi>(() => ({
    show: (target, anchor, opts) => controller.current!.show(opts?.owner ?? "manual", target, rectOf(anchor), opts?.element ?? (anchor instanceof Element ? anchor : undefined), opts?.immediate),
    hide: prefix => controller.current!.hide(prefix),
    leave: owner => controller.current!.leave(owner),
    move: (owner, anchor) => controller.current!.move(owner, rectOf(anchor)),
  }), []);
  useEffect(() => {
    if (outer) return;
    const escape = (event: KeyboardEvent) => { if (event.key === "Escape") controller.current!.hide(); };
    const reposition = () => {
      const current = controller.current!.active();
      if (!current?.element) return;
      if (!current.element.isConnected) controller.current!.hide();
      else controller.current!.move(current.owner, current.element.getBoundingClientRect());
    };
    // A tap/click anywhere that is neither the trigger nor the popup closes it (touch has no hover-out).
    const outside = (event: PointerEvent) => {
      const current = controller.current!.active();
      if (!current || !(event.target instanceof Element)) return;
      if (event.target.closest(".move-hover-board") || current.element?.contains(event.target)) return;
      controller.current!.hide();
    };
    window.addEventListener("keydown", escape);
    window.addEventListener("scroll", reposition, true);
    window.addEventListener("resize", reposition);
    window.addEventListener("pointerdown", outside, true);
    return () => {
      window.removeEventListener("keydown", escape); window.removeEventListener("scroll", reposition, true);
      window.removeEventListener("resize", reposition); window.removeEventListener("pointerdown", outside, true);
      controller.current!.dispose();
    };
  }, [outer]);
  if (outer) return <>{children}</>;
  return <Context.Provider value={api}>{children}
    {active && <MoveHoverBoard key={active.serial} fenBefore={active.target.fenBefore} line={active.target.line}
      {...(active.target.role ? { role: active.target.role } : {})} {...(active.target.label ? { label: active.target.label } : {})}
      {...(active.target.evalLabel ? { evalLabel: active.target.evalLabel } : {})} {...(active.target.maxPlies ? { maxPlies: active.target.maxPlies } : {})}
      orientation={active.target.orientation ?? orientation} anchor={active.anchor}
      onPopupEnter={() => controller.current!.popupEnter()} onPopupLeave={() => controller.current!.popupLeave()} />}
  </Context.Provider>;
}
