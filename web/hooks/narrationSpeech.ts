import type { MoveRef } from "../../shared/types";

export interface SpokenSentence { text: string; start: number; end: number }
/** Incomplete streamed tails are held until the next chunk or the final result. */
export function speechSentences(text: string, final: boolean): SpokenSentence[] {
  const sentences: SpokenSentence[] = [];
  const pattern = /\S[\s\S]*?[.!?](?=\s|$)/g;
  let end = 0;
  for (const match of text.matchAll(pattern)) {
    if (!final && match.index! + match[0].length === text.length) break;
    // Move numbers and evaluation decimals are not sentence endings.
    if (/^\d+\.$/.test(match[0])) continue;
    end = match.index! + match[0].length;
    sentences.push({ text: match[0], start: match.index!, end });
  }
  if (final && text.slice(end).trim()) { const tail = text.slice(end); const start = end + tail.search(/\S/); sentences.push({ text: text.slice(start), start, end: text.length }); }
  return sentences;
}
const pieceNames: Record<string, string> = { K: "king", Q: "queen", R: "rook", B: "bishop", N: "knight" };
export function spokenSan(san: string): string {
  if (/^O-O/.test(san)) return `${san.startsWith("O-O-O") ? "castle queenside" : "castle kingside"}${san.endsWith("#") ? ", checkmate" : san.endsWith("+") ? ", check" : ""}`;
  return san.replace(/^[KQRBN]/, p => `${pieceNames[p]} `).replace(/x/g, " takes ").replace(/=([QRBN])/, (_, p: string) => ` promotes to ${pieceNames[p]}`).replace(/#/g, ", checkmate").replace(/\+/g, ", check").replace(/([a-h])([1-8])/g, "$1 $2");
}
export function spokenText(sentence: SpokenSentence, refs: MoveRef[]) {
  let text = sentence.text;
  for (const ref of refs.filter(r => r.start >= sentence.start && r.end <= sentence.end).reverse()) text = text.slice(0, ref.start - sentence.start) + spokenSan(ref.san) + text.slice(ref.end - sentence.start);
  return text;
}

/** Owns only this panel's utterances. Never asks the browser for downloadable voices. */
export class NarrationSpeech {
  private queuedEnd = 0;
  private generation = 0;
  private queue: { sentence: SpokenSentence; refs: MoveRef[] }[] = [];
  private speaking = false;
  private finished = false;
  enabled = false;
  constructor(private synth: SpeechSynthesis, private utterance: (text: string) => SpeechSynthesisUtterance,
    private onSentence: (refs: MoveRef[]) => void, private onState: (playing: boolean) => void, private onError: () => void) {}
  stop() {
    if (this.speaking) this.synth.cancel();
    this.generation++; this.enabled = false; this.queue = []; this.speaking = false; this.queuedEnd = 0;
    this.onSentence([]); this.onState(false);
  }
  start() { this.stop(); this.enabled = true; this.finished = false; this.onState(true); }
  append(text: string, refs: MoveRef[], final: boolean) {
    if (!this.enabled) return;
    this.finished = final;
    for (const sentence of speechSentences(text, final)) if (sentence.end > this.queuedEnd) {
      this.queue.push({ sentence, refs: refs.filter(r => r.start >= sentence.start && r.end <= sentence.end) }); this.queuedEnd = sentence.end;
    }
    this.next();
  }
  private next() {
    if (!this.enabled || this.speaking) return;
    const item = this.queue.shift();
    if (!item) { if (this.finished) { this.enabled = false; this.onSentence([]); this.onState(false); } return; }
    const generation = this.generation, utterance = this.utterance(spokenText(item.sentence, item.refs));
    const voice = this.synth.getVoices().find(v => v.localService && v.lang.startsWith("en"));
    if (!voice) { this.stop(); this.onError(); return; }
    utterance.voice = voice; utterance.lang = voice.lang;
    utterance.onstart = () => { if (generation === this.generation) this.onSentence(item.refs); };
    utterance.onend = () => { if (generation !== this.generation) return; this.speaking = false; this.onSentence([]); this.next(); };
    utterance.onerror = () => { if (generation === this.generation) { this.stop(); this.onError(); } };
    this.speaking = true; this.synth.speak(utterance);
  }
}
