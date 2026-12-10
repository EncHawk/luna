import { useEffect, useRef } from "react";

// Scroll only the move container: scrollIntoView can also move the page/side panel.
export function keepCurrentMoveVisible(container: HTMLElement) {
  const current = container.querySelector<HTMLElement>('[aria-current="step"]');
  if (!current) return;
  const bounds = container.getBoundingClientRect(), item = current.getBoundingClientRect();
  if (item.top < bounds.top) container.scrollTop += item.top - bounds.top;
  else if (item.bottom > bounds.bottom) container.scrollTop += item.bottom - bounds.bottom;
}
export function useCurrentMove<T extends HTMLElement = HTMLOListElement>(cursor: number) {
  const ref = useRef<T>(null);
  useEffect(() => {
    const container = ref.current;
    if (!container) return;
    const update = () => keepCurrentMoveVisible(container);
    update();
    let frame = 0;
    const resize = () => { cancelAnimationFrame(frame); frame = requestAnimationFrame(update); };
    const observer = new ResizeObserver(resize);
    observer.observe(container);
    window.addEventListener("resize", resize);
    return () => { observer.disconnect(); window.removeEventListener("resize", resize); cancelAnimationFrame(frame); };
  }, [cursor]);
  return ref;
}
