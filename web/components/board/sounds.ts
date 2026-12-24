import type { Settings } from "../../../shared/types";

/**
 * Board sounds synthesised with the Web Audio API: no audio files are shipped.
 * The context is created lazily on first use, so nothing touches audio while sounds are off.
 */
export type BoardSound = "move" | "capture" | "castle" | "check" | "promote" | "mate";
export type SoundSet = Settings["board"]["soundSet"];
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

/** One decaying partial. `bend` is the pitch it falls (or rises) to, as a fraction of `frequency`. */
export interface Tone { frequency: number; type: OscillatorType; duration: number; gain: number; at: number; bend: number }
const tone = (frequency: number, duration: number, gain: number, at = 0, type: OscillatorType = "sine", bend = 1): Tone => ({ frequency, type, duration, gain, at, bend });
/** A struck object: a pitch-dropping body plus short inharmonic overtones, which is what makes a tap sound like a material. */
const knock = (pitch: number, gain: number, at = 0): Tone[] => [tone(pitch, .09, gain, at, "sine", .72), tone(pitch * 2.76, .045, gain * .45, at), tone(pitch * 5.4, .018, gain * .3, at, "triangle")];
const pad = (pitch: number, gain: number, at = 0): Tone[] => [tone(pitch, .11, gain, at, "sine", .55), tone(pitch * 1.9, .03, gain * .25, at)];
const chime = (pitch: number, gain: number, at = 0): Tone[] => [tone(pitch, .28, gain, at), tone(pitch * 2.42, .16, gain * .35, at), tone(pitch * 4.1, .07, gain * .18, at)];
const blip = (pitch: number, gain: number, at = 0, bend = 1.35): Tone[] => [tone(pitch, .07, gain, at, "square", bend)];

export const RECIPES: Record<SoundSet, Record<BoardSound, Tone[]>> = {
  wood: {
    move: knock(330, .32), capture: [...knock(250, .31), ...knock(410, .21, .038)], castle: [...knock(330, .26), ...knock(280, .28, .1)],
    check: [...knock(330, .28), ...chime(880, .1, .04)], promote: [...knock(330, .26), ...chime(660, .1, .06), ...chime(990, .1, .14)],
    mate: [...knock(220, .26), ...chime(523, .1, .08), ...chime(659, .1, .18), ...chime(784, .11, .28)],
  },
  felt: {
    move: pad(190, .4), capture: [...pad(150, .42), ...pad(230, .26, .05)], castle: [...pad(190, .34), ...pad(165, .36, .11)],
    check: [...pad(190, .34), ...pad(520, .16, .07)], promote: [...pad(190, .3), ...pad(390, .18, .08), ...pad(585, .16, .16)],
    mate: [...pad(130, .38), ...pad(330, .18, .12), ...pad(262, .2, .26)],
  },
  glass: {
    move: chime(1046, .13), capture: [...chime(784, .15), ...chime(1175, .1, .045)], castle: [...chime(1046, .11), ...chime(1318, .11, .1)],
    check: [...chime(1318, .12), ...chime(1568, .12, .08)], promote: [...chime(1046, .1), ...chime(1318, .1, .08), ...chime(1568, .11, .16)],
    mate: [...chime(1568, .1), ...chime(1318, .1, .11), ...chime(1046, .1, .22), ...chime(784, .13, .33)],
  },
  arcade: {
    move: blip(392, .07), capture: [...blip(523, .08, 0, .5), ...blip(196, .08, .06, .6)], castle: [...blip(392, .06), ...blip(523, .06, .08)],
    check: [...blip(784, .07), ...blip(784, .07, .1)], promote: [...blip(523, .06), ...blip(659, .06, .07), ...blip(784, .06, .14), ...blip(1046, .06, .21)],
    mate: [...blip(784, .07), ...blip(622, .07, .12, 1), ...blip(523, .07, .24, 1), ...blip(262, .08, .36, .5)],
  },
};

export function playBoardSound(sound: BoardSound, set: SoundSet = "wood"): boolean {
  try {
    context ??= factory();
    if (!context) return false;
    if (context.state === "suspended") void context.resume();
    const now = context.currentTime;
    for (const { frequency, type, duration, gain: level, at, bend } of RECIPES[set][sound]) {
      const osc = context.createOscillator(), gain = context.createGain(), start = now + at, end = start + duration;
      osc.type = type; osc.frequency.setValueAtTime(frequency, start);
      if (bend !== 1) osc.frequency.exponentialRampToValueAtTime(frequency * bend, end);
      gain.gain.setValueAtTime(level, start);
      gain.gain.exponentialRampToValueAtTime(0.001, end);
      osc.connect(gain); gain.connect(context.destination);
      osc.start(start); osc.stop(end + 0.02);
    }
    return true;
  } catch { return false; }
}
