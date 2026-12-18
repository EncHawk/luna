/**
 * Domain-adaptation questions for the Leela -> decoder bridge, after Bhaskar, Cheng & Chen,
 * "Language Models that Play Chess and Explain Their Moves" (arXiv:2610.03695v1), section 3.2 and table 7.
 *
 * The board never appears in the text: the decoder must read it from Leela's hidden states through
 * cross-attention. The text carries only `turn`, an optional move sequence in Lichess numbering, and
 * a question. Every answer is computed here and carries a `check` string that the scorer compares
 * exactly, so no judge is needed.
 *
 * Squares and pieces are written with dedicated tokens (`<e4>`, `<wN>`, `<empty>`), 77 in all,
 * which the kernel adds to the decoder's vocabulary.
 */
import { parseFen } from "chessops/fen";
import { Chess } from "chessops/chess";
import { parseSquare } from "chessops/util";
import type { Role } from "chessops/types";
import { Position } from "../../server/chess/position";
import { movesFrom } from "../../server/insights/tools";

export const FILES = "abcdefgh";
export const SQUARE_TOKENS = Array.from({ length: 64 }, (_, i) => `<${FILES[i % 8]}${Math.floor(i / 8) + 1}>`);
const ROLE_CHAR: Record<Role, string> = { pawn: "P", knight: "N", bishop: "B", rook: "R", queen: "Q", king: "K" };
const ROLES: Role[] = ["pawn", "knight", "bishop", "rook", "queen", "king"];
const VALUE: Record<Role, number> = { pawn: 1, knight: 3, bishop: 3, rook: 5, queen: 9, king: 0 };
export const PIECE_TOKENS = ["w", "b"].flatMap(c => ROLES.map(r => `<${c}${ROLE_CHAR[r]}>`));
export const EMPTY_TOKEN = "<empty>";
/** Every token the decoder gains, in a fixed order (64 squares, 12 pieces, empty). */
export const SPECIAL_TOKENS = [...SQUARE_TOKENS, ...PIECE_TOKENS, EMPTY_TOKEN];

export type Color = "white" | "black";
export const STAGES = ["static-current", "dynamic-current", "static-future", "dynamic-future"] as const;
export type Stage = typeof STAGES[number];
export const STATIC_TASKS = ["piece_on_square", "locate_piece", "file", "rank", "diagonal", "piece_counts", "material"] as const;
export const DYNAMIC_TASKS = ["piece_moves", "attack_defend", "captures", "checks", "check_escapes", "checkmate"] as const;
export type Task = typeof STATIC_TASKS[number] | typeof DYNAMIC_TASKS[number];

export interface QaRow {
  id: string;
  stage: Stage;
  task: Task;
  /** The position Leela encodes. */
  fen: string;
  /** Moves played from `fen` before the question applies (future stages), SAN. */
  moves: string[];
  /** Text the decoder sees as the user turn. */
  prompt: string;
  answer: string;
  /** Canonical, order-normalized answer the scorer compares exactly. */
  check: string;
  puzzleId: string;
}

export type Rng = () => number;
/** mulberry32: small, seeded, reproducible. */
export function rng(seed: number): Rng {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
export const pick = <T>(r: Rng, xs: readonly T[]): T => xs[Math.floor(r() * xs.length)]!;

const sq = (s: number) => SQUARE_TOKENS[s]!;
const pieceTok = (color: Color, role: Role) => `<${color[0]}${ROLE_CHAR[role]}>`;
const other = (c: Color): Color => c === "white" ? "black" : "white";
function chessOf(fen: string): Chess { return Chess.fromSetup(parseFen(fen).unwrap()).unwrap(); }
const list = (xs: string[]) => xs.length <= 1 ? xs.join("") : `${xs.slice(0, -1).join(", ")} and ${xs.at(-1)}`;

interface Move { uci: string; san: string; from: number; to: number; role: Role; promotion: Role | undefined; capture: boolean; check: boolean }
function legalMoves(fen: string): Move[] {
  const chess = chessOf(fen);
  return Position.fromFen(fen).legalMoves().map(m => {
    const from = parseSquare(m.from)!, to = parseSquare(m.to)!;
    const promo = m.promotion ? ROLES.find(r => ROLE_CHAR[r] === m.promotion!.toUpperCase()) : undefined;
    return { uci: m.uci, san: m.san, from, to, role: chess.board.get(from)!.role, promotion: promo,
      capture: m.flags.includes("capture"), check: m.flags.includes("check") };
  });
}
/** A move as tokens: piece, from, to, and the promoted piece if any. Castling is the king's move. */
function moveTokens(color: Color, m: Move) { return pieceTok(color, m.role) + sq(m.from) + sq(m.to) + (m.promotion ? pieceTok(color, m.promotion) : ""); }
const sortedMoves = (color: Color, ms: Move[]) => ms.map(m => moveTokens(color, m)).sort();

interface Ctx { fen: string; chess: Chess; turn: Color; r: Rng }
interface Made { question: string; answer: string; check: string }

function occupants(chess: Chess, squares: number[]) {
  return squares.flatMap(s => { const p = chess.board.get(s); return p ? [`${pieceTok(p.color, p.role)}${sq(s)}`] : []; });
}

const STATIC: Record<typeof STATIC_TASKS[number], (c: Ctx) => Made | undefined> = {
  piece_on_square({ chess, r }) {
    // Half the time ask about an occupied square so empty answers do not dominate.
    const occupied = [...chess.board.occupied];
    const s = r() < 0.6 && occupied.length ? pick(r, occupied) : Math.floor(r() * 64);
    const p = chess.board.get(s);
    const q = pick(r, [`What piece is on ${sq(s)}?`, `Which piece stands on ${sq(s)}?`, `What occupies ${sq(s)}?`]);
    return p ? { question: q, answer: `There is ${pieceTok(p.color, p.role)} on ${sq(s)}.`, check: pieceTok(p.color, p.role) }
      : { question: q, answer: `${sq(s)} is ${EMPTY_TOKEN}.`, check: EMPTY_TOKEN };
  },
  locate_piece({ chess, r }) {
    const present = PIECE_TOKENS.filter((_, i) => chess.board.pieces(i < 6 ? "white" : "black", ROLES[i % 6]!).nonEmpty());
    const tok = r() < 0.85 ? pick(r, present) : pick(r, PIECE_TOKENS);
    const i = PIECE_TOKENS.indexOf(tok);
    const squares = [...chess.board.pieces(i < 6 ? "white" : "black", ROLES[i % 6]!)].map(sq);
    const question = pick(r, [`Where is ${tok}?`, `On which squares is ${tok}?`, `Find every ${tok}.`]);
    return squares.length ? { question, answer: `${tok} occupies ${list(squares)}.`, check: squares.join(" ") }
      : { question, answer: `There is no ${tok} on the board.`, check: "none" };
  },
  file({ chess, r }) {
    const f = Math.floor(r() * 8);
    const squares = Array.from({ length: 8 }, (_, rank) => rank * 8 + f);
    const found = occupants(chess, squares);
    return { question: pick(r, [`Pieces on file ${sq(f)}--${sq(56 + f)}?`, `Walk the file from ${sq(f)} to ${sq(56 + f)}.`, `What stands on the ${FILES[f]}-file, from ${sq(f)} up?`]),
      answer: found.length ? `Walking the file: ${found.join(", ")}.` : "The file is empty.", check: found.join(" ") || "empty" };
  },
  rank({ chess, r }) {
    const k = Math.floor(r() * 8);
    const squares = Array.from({ length: 8 }, (_, f) => k * 8 + f);
    const found = occupants(chess, squares);
    return { question: pick(r, [`Pieces on rank ${sq(k * 8)}--${sq(k * 8 + 7)}?`, `Walk the rank from ${sq(k * 8)} to ${sq(k * 8 + 7)}.`, `What stands on rank ${k + 1}, from ${sq(k * 8)} across?`]),
      answer: found.length ? `Walking the rank: ${found.join(", ")}.` : "The rank is empty.", check: found.join(" ") || "empty" };
  },
  diagonal({ chess, r }) {
    for (let tries = 0; tries < 20; tries++) {
      const s = Math.floor(r() * 64), up = r() < 0.5;
      // Walk to the lower end, then collect up the diagonal (a1-h8 direction if `up`, else a8-h1 read from the bottom).
      let f = s % 8, k = Math.floor(s / 8);
      const df = up ? 1 : -1;
      while (k > 0 && f - df >= 0 && f - df < 8) { k--; f -= df; }
      const squares: number[] = [];
      for (; k < 8 && f >= 0 && f < 8; k++, f += df) squares.push(k * 8 + f);
      if (squares.length < 3) continue;
      const a = squares[0]!, b = squares.at(-1)!;
      const found = occupants(chess, squares);
      return { question: pick(r, [`Pieces on diagonal ${sq(a)}--${sq(b)}?`, `Walk the diagonal from ${sq(a)} to ${sq(b)}.`, `What stands on the ${sq(a)}--${sq(b)} diagonal?`]),
        answer: found.length ? `Walking the diagonal: ${found.join(", ")}.` : "Open diagonal: it is empty.", check: found.join(" ") || "empty" };
    }
  },
  piece_counts({ chess, r }) {
    const side = (c: Color) => ROLES.flatMap(role => { const n = chess.board.pieces(c, role).size(); return n ? [`${pieceTok(c, role)}${n}`] : []; }).join(" ");
    const text = `white: ${side("white")}; black: ${side("black")}`;
    return { question: pick(r, ["Piece counts of both sides?", "How many of each piece does each side have?", "Count every piece type for white and black."]), answer: `${text}.`, check: text };
  },
  material({ chess, r }) {
    const pts = (c: Color) => ROLES.reduce((sum, role) => sum + VALUE[role] * chess.board.pieces(c, role).size(), 0);
    const text = `white ${pts("white")}, black ${pts("black")}`;
    return { question: pick(r, ["Material points per side?", "Count material for both sides (pawn 1, knight 3, bishop 3, rook 5, queen 9).", "What is each side's material in points?"]),
      answer: `${text}.`, check: text };
  },
};

const DYNAMIC: Record<typeof DYNAMIC_TASKS[number], (c: Ctx) => Made | undefined> = {
  piece_moves({ fen, chess, turn, r }) {
    const moves = legalMoves(fen);
    if (!moves.length) return;
    const from = pick(r, [...new Set(moves.map(m => m.from))]);
    const p = chess.board.get(from)!;
    const dests = [...new Set(moves.filter(m => m.from === from).map(m => sq(m.to)))].sort();
    const tok = pieceTok(turn, p.role);
    return { question: pick(r, [`Legal moves for ${tok} on ${sq(from)}?`, `Where can ${tok} on ${sq(from)} go?`, `List the squares ${tok} on ${sq(from)} can move to.`]),
      answer: `${tok} on ${sq(from)} can go to ${list(dests)}.`, check: dests.join(" ") };
  },
  attack_defend({ chess, r }) {
    const occupied = [...chess.board.occupied].filter(s => chess.board.get(s)!.role !== "king");
    if (!occupied.length) return;
    const s = pick(r, occupied);
    const p = chess.board.get(s)!;
    const by = (c: Color) => [...chess.kingAttackers(s, c, chess.board.occupied)].map(a => `${pieceTok(c, chess.board.get(a)!.role)}${sq(a)}`).sort();
    const att = by(other(p.color)), def = by(p.color);
    const text = `attacked by ${att.join(" ") || "nothing"}; defended by ${def.join(" ") || "nothing"}`;
    return { question: pick(r, [`Attack/defend ${pieceTok(p.color, p.role)} on ${sq(s)}?`, `Who attacks and who defends ${pieceTok(p.color, p.role)} on ${sq(s)}?`, `List the attackers and defenders of ${sq(s)}.`]),
      answer: `${pieceTok(p.color, p.role)} on ${sq(s)} is ${text}.`, check: text };
  },
  captures({ fen, turn, r }) {
    const caps = sortedMoves(turn, legalMoves(fen).filter(m => m.capture));
    return { question: pick(r, [`What captures can ${turn} make?`, `List every capture for ${turn}.`, `Which moves by ${turn} take something?`]),
      answer: caps.length ? `${turn} can capture with ${list(caps)}.` : `${turn} has no captures.`, check: caps.join(" ") || "none" };
  },
  checks({ fen, turn, r }) {
    const checks = sortedMoves(turn, legalMoves(fen).filter(m => m.check));
    return { question: pick(r, [`What checks can ${turn} give?`, `List every checking move for ${turn}.`, `Which moves by ${turn} give check?`]),
      answer: checks.length ? `${turn} can check with ${list(checks)}.` : `${turn} has no checks.`, check: checks.join(" ") || "none" };
  },
  check_escapes({ fen, chess, turn, r }) {
    const question = pick(r, ["How to get out of check?", `What are ${turn}'s legal ways out of check?`, `List every way ${turn} can escape check.`]);
    if (!chess.isCheck()) return { question, answer: `${turn} is not in check.`, check: "not in check" };
    const moves = legalMoves(fen);
    const king = chess.board.kingOf(turn)!;
    const checkers = new Set(chess.kingAttackers(king, other(turn), chess.board.occupied));
    const kingMoves = sortedMoves(turn, moves.filter(m => m.from === king));
    const captures = sortedMoves(turn, moves.filter(m => m.from !== king && (checkers.has(m.to) || (m.capture && m.role === "pawn" && !chess.board.get(m.to)))));
    const blocks = sortedMoves(turn, moves.filter(m => m.from !== king)).filter(t => !captures.includes(t));
    const text = `capture: ${captures.join(" ") || "none"}; block: ${blocks.join(" ") || "none"}; king: ${kingMoves.join(" ") || "none"}`;
    return { question, answer: moves.length ? `${text}.` : `${text}. No legal move: checkmate.`, check: text };
  },
  checkmate({ chess, turn, r }) {
    const question = pick(r, ["Is it checkmate?", `Is ${turn} checkmated?`, "Is this position checkmate?"]);
    const king = pieceTok(turn, "king") + sq(chess.board.kingOf(turn)!);
    if (chess.isCheckmate()) return { question, answer: `Yes: ${king} is mated.`, check: "yes" };
    if (chess.isCheck()) return { question, answer: `No: ${king} is in check but can escape.`, check: "no check" };
    return { question, answer: `No: ${turn} is not in check.`, check: "no" };
  },
};

export const STAGE_TASKS: Record<Stage, readonly Task[]> = {
  "static-current": STATIC_TASKS, "dynamic-current": DYNAMIC_TASKS,
  "static-future": STATIC_TASKS, "dynamic-future": DYNAMIC_TASKS,
};

/**
 * Builds one question. For future stages `moves` (SAN, 1 to 8) are played from `fen` first and the
 * question is about the position they reach; Leela still encodes `fen`.
 */
export function makeRow(stage: Stage, task: Task, fen: string, moves: string[], r: Rng, puzzleId: string, id: string): QaRow | undefined {
  let reached = fen;
  let pos = Position.fromFen(fen);
  for (const san of moves) {
    const m = pos.legalMoves().find(x => x.san === san);
    if (!m) throw new Error(`illegal ${san} in ${reached}`);
    pos = pos.play(m.uci);
    reached = pos.fen();
  }
  const chess = chessOf(reached);
  const turn: Color = chess.turn;
  const made = (STATIC as Record<string, (c: Ctx) => Made | undefined>)[task]?.({ fen: reached, chess, turn, r })
    ?? (DYNAMIC as Record<string, (c: Ctx) => Made | undefined>)[task]!({ fen: reached, chess, turn, r });
  if (!made) return;
  const rootTurn: Color = fen.split(" ")[1] === "w" ? "white" : "black";
  const prompt = moves.length
    ? `turn: ${rootTurn}\nmoves: ${movesFrom(fen, moves)}\nAfter these moves, ${made.question.charAt(0).toLowerCase()}${made.question.slice(1)}`
    : `turn: ${rootTurn}\n${made.question}`;
  return { id, stage, task, fen, moves, prompt, answer: made.answer, check: made.check, puzzleId };
}

/** Pulls the canonical check string back out of a generated answer, task by task. */
export function extractCheck(task: Task, text: string): string {
  const t = text.trim();
  const toks = (s: string) => s.match(/<[^>\s]+>/g) ?? [];
  // Glue adjacent tokens with no space between them (moves, piece+square pairs).
  const groups = (s: string) => s.match(/(<[^>\s]+>)+/g) ?? [];
  const sortedGroups = (s: string) => groups(s).sort().join(" ");
  switch (task) {
    case "piece_on_square": return toks(t).find(x => PIECE_TOKENS.includes(x) || x === EMPTY_TOKEN) ?? "";
    case "locate_piece": return /no </.test(t) ? "none" : toks(t).filter(x => SQUARE_TOKENS.includes(x)).sort((a, b) => SQUARE_TOKENS.indexOf(a) - SQUARE_TOKENS.indexOf(b)).join(" ");
    case "file": case "rank": case "diagonal": return /empty/.test(t) && !groups(t.split(":")[1] ?? "").length ? "empty" : groups(t.split(":").slice(1).join(":")).join(" ");
    case "piece_counts": case "material": return t.replace(/\.$/, "");
    case "piece_moves": return toks(t.split("go to")[1] ?? "").sort().join(" ");
    case "attack_defend": {
      const m = t.match(/attacked by (.*?); defended by (.*?)\.?$/);
      if (!m) return "";
      const side = (s: string) => groups(s).sort().join(" ") || "nothing";
      return `attacked by ${side(m[1]!)}; defended by ${side(m[2]!)}`;
    }
    case "captures": case "checks": return /has no/.test(t) ? "none" : sortedGroups(t.split(" with ")[1] ?? "");
    case "check_escapes": {
      if (/not in check/.test(t)) return "not in check";
      const part = (name: string) => groups(t.match(new RegExp(`${name}: ([^;.]*)`))?.[1] ?? "").sort().join(" ") || "none";
      return `capture: ${part("capture")}; block: ${part("block")}; king: ${part("king")}`;
    }
    case "checkmate": return /^yes/i.test(t) ? "yes" : /in check/.test(t) && !/not in check/.test(t) ? "no check" : "no";
  }
}

/** Sanity: every row's own answer must round-trip through the extractor. */
export function selfCheck(row: QaRow): boolean { return extractCheck(row.task, row.answer) === row.check; }

