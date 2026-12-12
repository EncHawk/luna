# Talk-aloud move references

`MoveRef` is exported from `shared/types.ts`. Narration SSE emits
`{ event: "move_refs", data: { moveRefs: MoveRef[] } }` **before** any `token` events;
`done.data.moveRefs` repeats the same array (including cache hits).

```ts
interface MoveRef {
  id: string;
  san: string;
  start: number;
  end: number;
  fenBefore: string;
  line: string[]; // UCI: referenced move first, then its verified continuation
  lineSan: string[]; // same moves in SAN
  role: "played" | "refutation" | "better" | "threat";
}
```

Offsets are zero-based JavaScript/UTF-16 offsets into the concatenated narration
text, end-exclusive: `text.slice(start, end) === san`. Refs are ordered, do not
overlap, and have stable IDs within that result. Each occurrence has its own ref.
`fenBefore` is the position immediately before `line[0]`, not necessarily the
original board position. Lines are legal and come only from engine PVs, verified
played moves, or threat probes in the evidence packet. Never reconstruct a line
from prose. A repeated SAN can represent different positions; use the ref ID.

The UI renders a focusable `.narration-move` span with `data-move-ref={id}`.
`NarrationPanel` and `LessonText` accept `onMoveHover(ref | null)` for hover/focus
notifications. `MoveRefDelegate` consumes those tokens directly and plays `line`
from `fenBefore` without changing the main board. See [HOVER-BOARD.md](HOVER-BOARD.md).

The code renderer writes each move token and its ref together from replayed evidence.
Optional model responses contain only fact-selection JSON; they never supply words or
move tokens. Invalid JSON/IDs use code order. The SSE `postcheck` event remains for
compatibility with this construction guarantee, not an English claim parser. No raw
model content is shown. See [BOARD-CONTEXT.md](BOARD-CONTEXT.md).
