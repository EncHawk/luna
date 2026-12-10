import type { Settings } from "../../../shared/types";
import { useSettingsStore } from "../../state/settings";

export type BoardPrefs = Settings["board"];
/** Piece image size as a fraction of the square. */
export const PIECE_SCALE: Record<BoardPrefs["pieceSize"], number> = { small: 0.8, medium: 0.9, large: 1 };
export const BOARD_THEMES: { value: BoardPrefs["theme"]; label: string }[] = [
  { value: "green", label: "Green" }, { value: "wood", label: "Wood" }, { value: "blue", label: "Blue" }, { value: "slate", label: "Slate" },
];
export function useBoardPrefs(): BoardPrefs { return useSettingsStore(s => s.settings.board); }
