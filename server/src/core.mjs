import { createHash, timingSafeEqual } from "node:crypto";

export function sha256(value) {
  return createHash("sha256").update(value, "utf8").digest("hex");
}

export function verifySecret(received, expectedHash) {
  if (typeof received !== "string" || !expectedHash) return false;
  const actual = Buffer.from(sha256(received), "hex");
  const expected = Buffer.from(expectedHash, "hex");
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

export function buildReply(text, flow) {
  if (typeof text !== "string" || !Array.isArray(flow)) return null;
  for (const step of flow) {
    if (!step || step.type !== "reply" || typeof step.text !== "string") continue;
    const match = step.contains;
    if (typeof match !== "string" || text.toLocaleLowerCase().includes(match.toLocaleLowerCase())) {
      return step.text.replaceAll("{message}", text);
    }
  }
  return null;
}
