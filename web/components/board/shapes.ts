import type { Square } from "../../../shared/types";

/** User-drawn annotation colours. Arrows with from === to are drawn as circles. */
export type Brush = "green" | "red" | "blue" | "yellow";
export interface DrawnShape { from: Square; to: Square; brush: Brush }

/** Plain right-drag draws green; Shift red; Alt/Ctrl/Meta blue; Shift with Alt/Ctrl/Meta yellow. */
export function brushFor(modifiers: { shiftKey?: boolean; altKey?: boolean; ctrlKey?: boolean; metaKey?: boolean }): Brush {
  const alt = !!(modifiers.altKey || modifiers.ctrlKey || modifiers.metaKey);
  if (modifiers.shiftKey && alt) return "yellow";
  if (modifiers.shiftKey) return "red";
  return alt ? "blue" : "green";
}

/**
 * Drawing the same shape again removes it; drawing the same squares in another colour recolours it.
 * Returns a new list and never mutates the input.
 */
export function toggleShape(shapes: readonly DrawnShape[], shape: DrawnShape): DrawnShape[] {
  const index = shapes.findIndex(s => s.from === shape.from && s.to === shape.to);
  if (index < 0) return [...shapes, shape];
  if (shapes[index]!.brush === shape.brush) return shapes.filter((_, i) => i !== index);
  return shapes.map((s, i) => i === index ? shape : s);
}
