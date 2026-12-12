import type { VerificationContext } from "../facts/narration";
import type { Claim } from "../../shared/types";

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
