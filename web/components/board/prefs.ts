import type { Settings } from "../../../shared/types";
import { useSettingsStore } from "../../state/settings";

export type BoardPrefs = Settings["board"];
/** Piece image size as a fraction of the square. */
export const PIECE_SCALE: Record<BoardPrefs["pieceSize"], number> = { small: 0.8, medium: 0.9, large: 1 };
export const BOARD_THEMES: { value: BoardPrefs["theme"]; label: string }[] = [
  { value: "violet", label: "Violet" }, { value: "midnight", label: "Midnight" }, { value: "dusk", label: "Dusk" }, { value: "coral", label: "Coral" },
  { value: "mint", label: "Mint" }, { value: "ice", label: "Ice" }, { value: "sand", label: "Sand" }, { value: "mono", label: "Mono" },
  { value: "green", label: "Green" }, { value: "wood", label: "Wood" }, { value: "blue", label: "Blue" }, { value: "slate", label: "Slate" },
];
export const SOUND_SETS: { value: BoardPrefs["soundSet"]; label: string }[] = [
  { value: "wood", label: "Wood" }, { value: "felt", label: "Felt" }, { value: "glass", label: "Glass" }, { value: "arcade", label: "Arcade" },
];
export function useBoardPrefs(): BoardPrefs { return useSettingsStore(s => s.settings.board); }
