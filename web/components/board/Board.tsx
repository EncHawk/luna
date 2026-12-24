import { Arrows, type Arrow } from "./Arrows";
import { useEffect, useId, useRef, useState, type CSSProperties, type ReactNode } from "react";
import type { Color, Move, Square } from "../../../shared/types";
import { Piece, pieceNames } from "./Piece";
import { PromotionDialog } from "./PromotionDialog";
import { PIECE_SCALE, useBoardPrefs, type BoardPrefs } from "./prefs";
import { brushFor, toggleShape, type DrawnShape } from "./shapes";
import { clientToBoard, coordinatesToSquare, squareToCoordinates, useBoardInput } from "./useBoardInput";
import { useBoardMotion } from "./useBoardMotion";

interface BoardProps {
  board: string[]; orientation: Color; legalMoves: Move[]; turn: Color;
  lastMove?: { uci: string; san: string };
  arrows?: Arrow[]; highlights?: Square[];
  /** Engine best move, drawn as a faded arrow while the Settings "best-move arrow" preference is on. Pass it on Analyze only. */
  bestMove?: { from: Square; to: Square } | null;
  /** Absolutely positioned overlays (for example an explain badge) drawn above the board; keep them pointer-events:none except their chips. */
  overlay?: ReactNode;
  /** Overrides the saved board display preferences for this board only. */
  prefs?: Partial<BoardPrefs>;
  shapes?: DrawnShape[]; onShapesChange?: (shapes: DrawnShape[]) => void;
  /** Review verdict for the last move, drawn as a tile on the corner of its square. */
  moveTile?: { square: Square; glyph: string; tone: string } | undefined;
  check?: Square; interactive: boolean; onMove: (uci: string) => void;
}
interface Drag { from: Square; letter: string; x: number; y: number; startX: number; startY: number; moved: boolean }
function MoveTile({ square, glyph, tone, orientation }: { square: Square; glyph: string; tone: string; orientation: Color }) {
  const { x, y } = squareToCoordinates(square, orientation), left = Math.min(x + 72, 758), top = Math.max(y - 14, 2);
  return <g className={`move-tile ${tone}`} pointerEvents="none" aria-hidden="true"><rect x={left} y={top} width="40" height="40" rx="10" /><text x={left + 20} y={top + 29}>{glyph}</text></g>;
}
/** Pointer travel (board units, 100 per square) before a press becomes a visible drag. */
const DRAG_THRESHOLD = 8;

export function Board({ board, orientation, legalMoves, turn, lastMove, check, interactive, onMove, arrows = [], highlights = [], bestMove, overlay, moveTile, prefs: override, shapes: savedShapes, onShapesChange }: BoardProps) {
  const saved = useBoardPrefs(), prefs = override ? { ...saved, ...override } : saved;
  const scale = PIECE_SCALE[prefs.pieceSize];
  const input = useBoardInput(legalMoves, onMove);
  const svg = useRef<SVGSVGElement>(null);
  const gradient = `${useId().replace(/:/g, "")}-check`;
  const [drag, setDrag] = useState<Drag | null>(null);
  const [localShapes, setLocalShapes] = useState<DrawnShape[]>([]);
  const shapes = savedShapes ?? localShapes;
  const setShapes = (next: DrawnShape[] | ((previous: DrawnShape[]) => DrawnShape[])) => { const value = typeof next === "function" ? next(shapes) : next; if (onShapesChange) onShapesChange(value); else setLocalShapes(value); };
  const [drawing, setDrawing] = useState<DrawnShape | null>(null);
  const dropped = useRef<Square | null>(null);
  const position = board.join("/");
  // Drawn shapes belong to one position: any move or navigation clears them.
  useEffect(() => { setLocalShapes([]); setDrawing(null); setDrag(null); }, [position]);
  const motion = useBoardMotion(board, { animate: prefs.animation, sound: prefs.sounds ? prefs.soundSet : null, lastMove }, dropped);
  const slides = new Map(motion.moves.map(move => [move.to, move]));

  const squares = board.flatMap((rank, row) => [...rank].map((letter, file) => ({ letter, square: `${String.fromCharCode(97 + file)}${8 - row}` as Square, row, file })));
  const targets = new Set(legalMoves.filter(m => m.from === (drag?.from ?? input.selected)).map(m => m.to));
  // Keyboard move entry is Tab to a square, then Enter/Space: movable pieces and the selected piece's targets are the tab stops. Arrow keys never move focus; they always navigate moves.
  const origins = new Set(legalMoves.map(m => m.from)), selectedTargets = new Set(legalMoves.filter(m => m.from === input.selected).map(m => m.to));
  const pointAt = (e: { clientX: number; clientY: number }) => clientToBoard(e.clientX, e.clientY, svg.current!.getBoundingClientRect());
  const hovered = drag?.moved ? coordinatesToSquare(drag.x, drag.y, orientation) : null;
  const engine: Arrow[] = bestMove && prefs.bestMoveArrow && !arrows.some(a => a.from === bestMove.from && a.to === bestMove.to) ? [{ from: bestMove.from, to: bestMove.to, kind: "best", faded: true }] : [];
  const drawn: Arrow[] = [...shapes, ...(drawing ? [drawing] : [])].map(s => ({ from: s.from, to: s.to, kind: s.brush }));
  const ranks = orientation === "w" ? "87654321" : "12345678", files = orientation === "w" ? "abcdefgh" : "hgfedcba";

  // A mouse press never focuses a square (no ring, no widget holding the arrow keys): it drops focus so the window shortcuts own the arrows. Keyboard users Tab to squares instead.
  return <div className={`board-shell coords-${prefs.coordinates}`} data-board-theme={prefs.theme} data-piece-size={prefs.pieceSize}>
    <svg ref={svg} className="chessboard" viewBox="0 0 800 800" role="group" aria-label="Chess board" aria-busy={!interactive}
      onContextMenu={e => e.preventDefault()}
      onPointerMove={e => {
        if (drawing) {
          const { x, y } = pointAt(e), to = coordinatesToSquare(x, y, orientation);
          if (to && to !== drawing.to) setDrawing({ ...drawing, to });
          return;
        }
        if (!drag || input.pointerFrom.current !== drag.from) return;
        const { x, y } = pointAt(e);
        setDrag({ ...drag, x, y, moved: drag.moved || Math.hypot(x - drag.startX, y - drag.startY) > DRAG_THRESHOLD });
      }}
      onPointerUp={e => {
        if (drawing) {
          if (e.button === 2) setShapes(current => toggleShape(current, drawing));
          setDrawing(null); return;
        }
        const from = input.pointerFrom.current;
        input.pointerFrom.current = null; setDrag(null);
        if (!from || !interactive) return;
        const { x, y } = pointAt(e);
        const to = coordinatesToSquare(x, y, orientation);
        if (to && to !== from) { input.dragged.current = true; dropped.current = to; input.drop(from, to); }
      }} onPointerCancel={() => { input.pointerFrom.current = null; setDrag(null); setDrawing(null); }}>
      <defs><radialGradient id={gradient}><stop offset="0%" stopColor="var(--check-glow)" stopOpacity="1" /><stop offset="35%" stopColor="var(--check-glow)" stopOpacity=".85" /><stop offset="100%" stopColor="var(--check-glow)" stopOpacity="0" /></radialGradient></defs>
      {squares.map(({ letter, square, row, file }) => {
        const { x, y } = squareToCoordinates(square, orientation);
        const selected = input.selected === square || drag?.moved && drag.from === square;
        const last = lastMove && (lastMove.uci.slice(0, 2) === square || lastMove.uci.slice(2, 4) === square);
        const label = letter === "." ? `${square} empty` : `${square} ${letter === letter.toUpperCase() ? "white" : "black"} ${pieceNames[letter.toLowerCase()]}`;
        return <g key={square} role="button" tabIndex={interactive && (origins.has(square) || selectedTargets.has(square)) ? 0 : -1} data-square={square} aria-label={label} aria-pressed={!!selected} aria-disabled={!interactive}
          onMouseDown={e => { e.preventDefault(); (document.activeElement as HTMLElement | SVGElement | null)?.blur?.(); }}
          onPointerDown={e => {
            input.dragged.current = false;
            if (e.button === 2) {
              e.preventDefault();
              setDrawing({ from: square, to: square, brush: brushFor(e) });
              try { svg.current?.setPointerCapture(e.pointerId); } catch {}
              return;
            }
            if (e.button !== 0) return;
            if (shapes.length && !savedShapes) setShapes([]);
            if (interactive && legalMoves.some(m => m.from === square)) {
              input.pointerFrom.current = square;
              e.currentTarget.setPointerCapture(e.pointerId);
              const { x: px, y: py } = pointAt(e);
              setDrag({ from: square, letter, x: px, y: py, startX: px, startY: py, moved: false });
            }
          }}
          onClick={() => { if (input.dragged.current) { input.dragged.current = false; return; } if (interactive) input.activate(square); }}
          onKeyDown={e => { if (interactive && (e.key === "Enter" || e.key === " ")) { e.preventDefault(); input.activate(square); } }}>
          <rect x={x} y={y} width="100" height="100" className={(row + file) % 2 === 0 ? "square-light" : "square-dark"} />
          {last && <rect x={x} y={y} width="100" height="100" className="last-move" />}
          {highlights.includes(square) && <rect x={x} y={y} width="100" height="100" className="selected-square" />}
          {selected && <rect x={x} y={y} width="100" height="100" className="selected-square" />}
          {hovered === square && targets.has(square) && <rect x={x + 4} y={y + 4} width="92" height="92" className="drag-over" />}
          {check === square && <rect x={x} y={y} width="100" height="100" className="check-square" fill={`url(#${gradient})`} />}
          <rect x={x + 3} y={y + 3} width="94" height="94" className="square-focus" />
        </g>;
      })}
      <g pointerEvents="none" aria-hidden="true">
        {squares.map(({ letter, square, row, file }) => {
          const { x, y } = squareToCoordinates(square, orientation);
          const slide = slides.get(square), from = slide ? squareToCoordinates(slide.from, orientation) : null;
          const ghost = drag?.moved && drag.from === square;
          const light = (row + file) % 2 === 0 ? "on-light" : "on-dark";
          return <g key={square}>
            {prefs.coordinates === "inside" && x === 0 && <text x={x + 6} y={y + 17} className={`coordinate ${light}`}>{square[1]}</text>}
            {prefs.coordinates === "inside" && y === 700 && <text x={x + 86} y={y + 94} className={`coordinate ${light}`}>{square[0]}</text>}
            {letter !== "." && (from
              ? <g key={`${square}-${motion.token}`} className="piece-slide" data-slide={`${slide!.from}${square}`} style={{ "--slide-x": `${from.x - x}px`, "--slide-y": `${from.y - y}px` } as CSSProperties}><Piece letter={letter} x={x} y={y} scale={scale} /></g>
              : <Piece letter={letter} x={x} y={y} scale={scale} {...(ghost ? { className: "piece-ghost" } : {})} />)}
            {targets.has(square) && <circle cx={x + 50} cy={y + 50} r={letter === "." ? 12 : 44} className={letter === "." ? "legal-dot" : "legal-capture"} />}
          </g>;
        })}
      </g>
      {moveTile && <MoveTile {...moveTile} orientation={orientation} />}
      <Arrows arrows={[...engine, ...arrows, ...drawn]} orientation={orientation} />
      {drag?.moved && drag.letter !== "." && <g className="drag-piece" pointerEvents="none" aria-hidden="true"><Piece letter={drag.letter} x={drag.x - 50} y={drag.y - 50} scale={scale * 1.08} /></g>}
    </svg>
    {prefs.coordinates === "outside" && <div className="coords-outer" aria-hidden="true">
      <div className="coords-ranks">{[...ranks].map(rank => <span key={rank}>{rank}</span>)}</div>
      <div className="coords-files">{[...files].map(file => <span key={file}>{file}</span>)}</div>
    </div>}
    {overlay}
    {input.promotion.length > 0 && <PromotionDialog moves={input.promotion} color={turn} orientation={orientation} onChoose={input.promote} />}
  </div>;
}
