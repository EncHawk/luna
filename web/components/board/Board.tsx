import { Arrows, type Arrow } from "./Arrows";
import { useRef, useState } from "react";
import type { Color, Move, Square } from "../../../shared/types";
import { Piece, pieceNames } from "./Piece";
import { PromotionDialog } from "./PromotionDialog";
import { coordinatesToSquare, squareToCoordinates, useBoardInput } from "./useBoardInput";

interface BoardProps {
  board: string[]; orientation: Color; legalMoves: Move[]; turn: Color;
  lastMove?: { uci: string; san: string };
  arrows?: Arrow[]; highlights?: Square[];
  check?: Square; interactive: boolean; onMove: (uci: string) => void;
}
export function Board({ board, orientation, legalMoves, turn, lastMove, check, interactive, onMove, arrows = [], highlights = [] }: BoardProps) {
  const [focused, setFocused] = useState<Square>(orientation === "w" ? "a1" : "h8");
  const input = useBoardInput(legalMoves, onMove);
  const svg = useRef<SVGSVGElement>(null);
  const squares = board.flatMap((rank, row) => [...rank].map((letter, file) => ({ letter, square: `${String.fromCharCode(97 + file)}${8 - row}` as Square, row, file })));
  const targets = new Set(legalMoves.filter(m => m.from === input.selected).map(m => m.to));
  return <div className="board-shell">
    <svg ref={svg} className="chessboard" viewBox="0 0 800 800" role="group" aria-label="Chess board" aria-busy={!interactive}
      onPointerUp={e => {
        const from = input.pointerFrom.current;
        input.pointerFrom.current = null;
        if (!from || !interactive) return;
        const bounds = e.currentTarget.getBoundingClientRect();
        const to = coordinatesToSquare((e.clientX - bounds.left) * 800 / bounds.width, (e.clientY - bounds.top) * 800 / bounds.height, orientation);
        if (to && to !== from) { input.dragged.current = true; input.drop(from, to); }
      }} onPointerCancel={() => { input.pointerFrom.current = null; }}>
      {squares.map(({ letter, square, row, file }) => {
        const { x, y } = squareToCoordinates(square, orientation);
        const selected = input.selected === square;
        const last = lastMove && (lastMove.uci.slice(0, 2) === square || lastMove.uci.slice(2, 4) === square);
        const label = letter === "." ? `${square} empty` : `${square} ${letter === letter.toUpperCase() ? "white" : "black"} ${pieceNames[letter.toLowerCase()]}`;
        return <g key={square} role="button" tabIndex={interactive && square === focused ? 0 : -1} onFocus={() => setFocused(square)} data-square={square} aria-label={label} aria-pressed={selected} aria-disabled={!interactive}
          onPointerDown={e => {
            input.dragged.current = false;
            if (interactive && e.button === 0 && legalMoves.some(m => m.from === square)) {
              input.pointerFrom.current = square;
              e.currentTarget.setPointerCapture(e.pointerId);
            }
          }}
          onClick={() => { if (input.dragged.current) { input.dragged.current = false; return; } if (interactive) input.activate(square); }}
          onKeyDown={e => {
            if (!interactive) return;
            if (e.key === "Enter" || e.key === " ") { e.preventDefault(); input.activate(square); return; }
            const delta = ({ ArrowLeft: [-100, 0], ArrowRight: [100, 0], ArrowUp: [0, -100], ArrowDown: [0, 100] } as Record<string, number[]>)[e.key];
            if (delta) {
              e.preventDefault(); e.stopPropagation();
              const next = coordinatesToSquare(x + delta[0]!, y + delta[1]!, orientation);
              if (next) svg.current?.querySelector<SVGGElement>(`[data-square="${next}"]`)?.focus();
            }
          }}>
          <rect x={x} y={y} width="100" height="100" className={(row + file) % 2 === 0 ? "square-light" : "square-dark"} />
          {last && <rect x={x} y={y} width="100" height="100" className="last-move" />}
          {highlights.includes(square) && <rect x={x} y={y} width="100" height="100" className="selected-square" />}
          {selected && <rect x={x} y={y} width="100" height="100" className="selected-square" />}
          {check === square && <rect x={x} y={y} width="100" height="100" className="check-square" />}
          <rect x={x + 3} y={y + 3} width="94" height="94" className="square-focus" />
        </g>;
      })}
      <g pointerEvents="none" aria-hidden="true">
        {squares.map(({ letter, square }) => {
          const { x, y } = squareToCoordinates(square, orientation);
          return <g key={square}>
            {x === 0 && <text x={x + 6} y={y + 17} className="coordinate">{square[1]}</text>}
            {y === 700 && <text x={x + 86} y={y + 94} className="coordinate">{square[0]}</text>}
            {letter !== "." && <Piece letter={letter} x={x} y={y} />}
            {targets.has(square) && <circle cx={x + 50} cy={y + 50} r={letter === "." ? 12 : 44} className={letter === "." ? "legal-dot" : "legal-capture"} />}
          </g>;
        })}
      </g>
      <Arrows arrows={arrows} orientation={orientation} />
    </svg>
    {input.promotion.length > 0 && <PromotionDialog moves={input.promotion} color={turn} onChoose={input.promote} />}
  </div>;
}
