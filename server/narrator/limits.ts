export const levels = {
    beginner: { words: 120, lines: 1, plies: 3, style: "A short, concrete reply sequence." },
    intermediate: { words: 220, lines: 2, plies: 8, style: "Key moments and the resulting board, not a move list." },
    advanced: { words: 300, lines: 3, plies: 12, style: "Key moments, endpoint structure and the alternative's outcome." },
} as const;
export const wordCount = (text: string) => text.trim() ? text.trim().split(/\s+/).length : 0;
