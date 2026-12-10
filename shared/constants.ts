export const START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
export const PIECE_VALUES = { p: 1, n: 3, b: 3, r: 5, q: 9, k: 0 } as const;
export const CLASSIFICATION_THRESHOLDS = { best: 0.5, inaccuracy: 5, mistake: 10, blunder: 15 } as const;

export const SOCRATIC_SCORE_CAPS = [100, 90, 70, 50] as const;

export const MAIA_RATINGS = [1100, 1300, 1500, 1700, 1900] as const;
