import type { MoveRef } from "../../shared/types";
export interface MoveTextProps {
  moveRefs?: MoveRef[] | undefined;
  activeMoveIds?: string[] | undefined;
  onMoveHover?: ((ref: MoveRef | null) => void) | undefined;
  onMoveSpeak?: ((ref: MoveRef | null) => void) | undefined;
}
export function MoveText({ text, offset = 0, moveRefs = [], activeMoveIds = [], onMoveHover }: MoveTextProps & { text: string; offset?: number }) {
  const nodes = []; let cursor = 0;
  for (const ref of moveRefs) {
    const start = ref.start - offset, end = ref.end - offset;
    if (start < cursor || end > text.length || text.slice(start, end) !== ref.san) continue;
    nodes.push(text.slice(cursor, start));
    nodes.push(<span key={ref.id} className={`narration-move${activeMoveIds.includes(ref.id) ? " speaking" : ""}`} data-move-ref={ref.id} tabIndex={0}
      aria-label={`${ref.san}, ${ref.role} line`} onMouseEnter={() => onMoveHover?.(ref)} onMouseLeave={() => onMoveHover?.(null)} onFocus={() => onMoveHover?.(ref)} onBlur={() => onMoveHover?.(null)}>{ref.san}</span>);
    cursor = end;
  }
  nodes.push(text.slice(cursor)); return <>{nodes}</>;
}
