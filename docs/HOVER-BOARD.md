# Move hover board

`web/components/board/MoveRefDelegate.tsx` wraps explanation text, claim chips,
or evidence lines. It delegates pointer/focus events from descendants with
`data-move-ref="<id>"` and looks up the matching entry in `moveRefs`. Plain
prose tokens receive `tabindex="0"` when needed. Existing tab order is preserved.
Keep the `moveRefs` array stable while moving the pointer; replacing it dismisses
the previous explanation's popup.

```tsx
const preview = useRef<MoveRefHandle>(null);
<MoveRefDelegate ref={preview} moveRefs={moveRefs} orientation={orientation}>
  <span data-move-ref={moveRefs[0].id}>{moveRefs[0].san}</span>
</MoveRefDelegate>
```

The local structural `MoveRef` type is exported from the delegate and from
`moveHover.ts`: `{ id, san, start, end, fenBefore, line, lineSan, role }`.
`line` contains UCI moves starting with the mentioned move. `lineSan` is a string
array. `start`/`end` are UTF-16, end-exclusive prose offsets used by the text
renderer; the delegate only uses the id. The board calculates legal SAN itself
rather than trusting `lineSan`. The role union is
`played` / `refutation` / `better` / `threat`, displayed as
"Your move" / "Refutation" / "Better was" / "Threat".

For voice playback, call `preview.current?.play(moveRef, tokenElement)` when the
sentence starts. An anchor can also be an element rect or `{ x, y, rect? }` in
viewport coordinates. Omitting it finds the matching token, falling back to the
delegate container. Calling `play` again restarts the animation; `preview.current?.hide()` stops/unmounts it.
Hovering/focusing a different token takes over playback. Escape dismisses it;
leaving the token dismisses after 140ms, allowing quick re-hover without restart.

The 200px board uses the app's `Board`, pieces, theme, arrows and slide motion,
with input and sounds off. It shows the starting position for 800ms, then advances
every 800ms and holds the final ply. Reduced motion preserves the steps and
removes slides. Long captions follow the newest move automatically. Invalid lines show only the starting position; invalid FENs use
an empty board. Placement flips around viewport edges and avoids the token's
whole bounding rect. If no safe space exists, the popup stays hidden.

`MoveHoverBoard` can also be rendered directly with `{ fenBefore, line, lineSan,
orientation, role, anchor }`; its owner controls dismissal. The delegate portals
the popup to `document.body` so bounded explanation panels do not clip it.
