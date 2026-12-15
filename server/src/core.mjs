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
    const matches = typeof step.contains === "string"
      ? text.toLocaleLowerCase().includes(step.contains.toLocaleLowerCase())
      : typeof step.equals === "string"
        ? text.trim().toLocaleLowerCase() === step.equals.toLocaleLowerCase()
        : typeof step.startsWith === "string"
          ? text.trim().toLocaleLowerCase().startsWith(step.startsWith.toLocaleLowerCase())
          : true;
    if (matches) return step.text.replaceAll("{message}", text);
  }
  return null;
}
