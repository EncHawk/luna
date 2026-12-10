/**
 * Move and capture sounds synthesised with the Web Audio API: no audio files are shipped.
 * The context is created lazily on first use, so nothing touches audio while sounds are off.
 */
export type BoardSound = "move" | "capture";
type AudioContextLike = Pick<AudioContext, "currentTime" | "destination" | "createOscillator" | "createGain" | "state" | "resume">;
let context: AudioContextLike | null = null;
function browserContext(): AudioContextLike | null {
  const scope = globalThis as { AudioContext?: typeof AudioContext; webkitAudioContext?: typeof AudioContext };
  const Ctor = scope.AudioContext ?? scope.webkitAudioContext;
  return Ctor ? new Ctor() : null;
}
let factory: () => AudioContextLike | null = browserContext;
/** Test seam: swap the context factory (pass null to restore the browser default). */
export function setAudioFactory(next: (() => AudioContextLike | null) | null) { context = null; factory = next ?? browserContext; }

/** Tone recipes: a soft wooden tap for a move, a lower double knock for a capture. */
export const RECIPES: Record<BoardSound, { frequency: number; type: OscillatorType; duration: number; gain: number; at: number }[]> = {
  move: [{ frequency: 520, type: "triangle", duration: 0.07, gain: 0.18, at: 0 }],
  capture: [{ frequency: 300, type: "triangle", duration: 0.08, gain: 0.22, at: 0 }, { frequency: 190, type: "sine", duration: 0.11, gain: 0.2, at: 0.045 }],
};

export function playBoardSound(sound: BoardSound): boolean {
  try {
    context ??= factory();
    if (!context) return false;
    if (context.state === "suspended") void context.resume();
    const now = context.currentTime;
    for (const tone of RECIPES[sound]) {
      const osc = context.createOscillator(), gain = context.createGain();
      osc.type = tone.type; osc.frequency.setValueAtTime(tone.frequency, now + tone.at);
      osc.frequency.exponentialRampToValueAtTime(tone.frequency * 0.6, now + tone.at + tone.duration);
      gain.gain.setValueAtTime(tone.gain, now + tone.at);
      gain.gain.exponentialRampToValueAtTime(0.001, now + tone.at + tone.duration);
      osc.connect(gain); gain.connect(context.destination);
      osc.start(now + tone.at); osc.stop(now + tone.at + tone.duration + 0.02);
    }
    return true;
  } catch { return false; }
}
