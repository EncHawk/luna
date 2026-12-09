import type { VerificationContext } from "../facts/narration";
import type { Claim, EvidencePacket, PostCheck } from "../../shared/types";

export function verifyClaims(claims: Claim[], context: VerificationContext): Claim[] {
  let principle = false;
  return claims.map(c => {
    if (c.type === "principle") {
      if (principle) return { ...c, status: "dropped", reason: "Only one principle is allowed" };
      principle = true; return { ...c, status: "principle", text: c.params.text };
    }
    const result = context.verify(c);
    return result ? { ...c, ...result, status: "verified" } : { ...c, text: "", status: "dropped", reason: "Independent verification failed" };
  });
}

export function postCheck(text: string, packet: EvidencePacket, claims: Claim[]): PostCheck {
  const approved = claims.filter(c => c.status === "verified");
  const evidence = [...approved.map(c => c.text), ...packet.lines.flatMap(l => l.pvSan), packet.playedMove?.move.san ?? "", ...packet.playedMove?.refutationPv ?? [], ...Object.values(packet.threats).filter(t => t.real).flatMap(t => t.pvSan ?? [])].join(" ");
  const squares = new Set([...evidence.matchAll(/\b[a-h][1-8]\b/g)].map(m => m[0]));
  for (const c of approved) for (const sq of c.squares) squares.add(sq);
  const sans = new Set([...packet.lines.flatMap(l => l.pvSan), packet.playedMove?.move.san, ...packet.playedMove?.refutationPv ?? [], ...Object.values(packet.threats).filter(t => t.real).flatMap(t => t.pvSan ?? [])]);
  // Include verified move-bearing fact SAN (some aren't in the engine top lines).
  for (const m of evidence.matchAll(/\b(?:[KQRBN][a-h1-8]{0,2}x?[a-h][1-8](?:=[QRBN])?|[a-h]x?[a-h]?[1-8](?:=[QRBN])?|O-O(?:-O)?)[+#]?/g)) sans.add(m[0]);
  const allowedPieces = [...packet.position.pieces.w, ...packet.position.pieces.b].join(" ") + " " + approved.map(c => c.text).join(" ");
  const names: Record<string, string> = { pawn: "P", knight: "N", bishop: "B", rook: "R", queen: "Q", king: "K" };
  const flagged: string[] = [];
  for (const sentence of text.split(/(?<=[.!?])\s+|\n+/).filter(Boolean)) {
    let bad = false;
    for (const m of sentence.matchAll(/\b(?:[KQRBN][a-z1-9]{0,2}x?[a-z][0-9](?:=[QRBN])?|[a-h][1-8][a-h][1-8][qrbn]?|0-0(?:-0)?)[+#]?/g)) if (!sans.has(m[0])) bad = true;
    for (const m of sentence.matchAll(/\b[a-h][1-8]\b/g)) if (!squares.has(m[0]) && !sans.has(m[0])) bad = true;
    for (const m of sentence.matchAll(/\b(?:[KQRBN][a-h1-8]{0,2}x?[a-h][1-8](?:=[QRBN])?|[a-h]x[a-h][1-8](?:=[QRBN])?|[a-h][18]=[QRBN]|O-O(?:-O)?)[+#]?/g)) if (!sans.has(m[0])) bad = true;
    for (const m of sentence.matchAll(/\b(pawn|knight|bishop|rook|queen|king)\s+(?:on\s+)?([a-h][1-8])\b/gi)) {
      if (!allowedPieces.includes(`${names[m[1]!.toLowerCase()]}${m[2]}`) && !approved.some(c => c.text.toLowerCase().includes(`${m[1]!.toLowerCase()} on ${m[2]}`))) bad = true;
    }
    // Concrete tactical assertions must have that typed support, even if every square is familiar.
    for (const [pattern, types] of [[/\bpin(?:s|ned)?\b/i, ["pins", "position_fact"]], [/\bfork(?:s|ed)?\b/i, ["forks", "position_fact"]], [/\bcheckmate|\bmate in\b/i, ["is_mate", "position_fact"]], [/\btrapped\b/i, ["trapped"]]] as const) {
      if (pattern.test(sentence) && !approved.some(c => (types as readonly string[]).includes(c.type) && (c.type !== "position_fact" || pattern.test(c.text)))) bad = true;
    }
    if (bad) flagged.push(sentence);
  }
  return { ok: flagged.length === 0, flagged };
}
