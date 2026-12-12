import type { Level, MoveRef } from "./types";
export type CoachingSection = "opening" | "main" | "endpoint" | "better" | "better_line" | "better_endpoint" | "takeaway";
export interface CoachingPart {
    text: string;
    move?: Omit<MoveRef, "id" | "start" | "end">;
}
export interface CoachingFact {
    id: string;
    kind: string;
    section: CoachingSection;
    priority: number;
    required: boolean;
    data: Record<string, unknown>;
    variants: CoachingPart[][];
}
export interface CoachingPlan {
    fen: string;
    level: Level;
    horizon: number;
    facts: CoachingFact[];
    gaps?: {reason:string;detector?:string}[];
}
export interface FactSelection {
    factIds: string[];
}
