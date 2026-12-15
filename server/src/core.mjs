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


// Atomically claim a Telegram update ID so webhook retries cannot execute it twice.
export async function claimWebhookUpdate(db, botId, updateId) {
  const result = await db.query(
    "INSERT INTO telegram_updates(bot_id, update_id) VALUES($1,$2) ON CONFLICT(bot_id, update_id) DO NOTHING RETURNING update_id",
    [botId, updateId]
  );
  return result.rowCount === 1;
}

export async function releaseWebhookUpdate(db, botId, updateId) {
  await db.query("DELETE FROM telegram_updates WHERE bot_id=$1 AND update_id=$2", [botId, updateId]);
}
