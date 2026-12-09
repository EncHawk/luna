import { memo } from "react";
import wP from "../../assets/pieces/wP.svg";
import wN from "../../assets/pieces/wN.svg";
import wB from "../../assets/pieces/wB.svg";
import wR from "../../assets/pieces/wR.svg";
import wQ from "../../assets/pieces/wQ.svg";
import wK from "../../assets/pieces/wK.svg";
import bP from "../../assets/pieces/bP.svg";
import bN from "../../assets/pieces/bN.svg";
import bB from "../../assets/pieces/bB.svg";
import bR from "../../assets/pieces/bR.svg";
import bQ from "../../assets/pieces/bQ.svg";
import bK from "../../assets/pieces/bK.svg";

const images: Record<string, string> = { P: wP, N: wN, B: wB, R: wR, Q: wQ, K: wK, p: bP, n: bN, b: bB, r: bR, q: bQ, k: bK };
export const pieceNames: Record<string, string> = { p: "pawn", n: "knight", b: "bishop", r: "rook", q: "queen", k: "king" };
export const Piece = memo(function Piece({ letter, x, y }: { letter: string; x: number; y: number }) {
  return <image href={images[letter]} x={x} y={y} width="100" height="100" pointerEvents="none" aria-hidden="true" />;
});
