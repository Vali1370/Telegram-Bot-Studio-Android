import http from "node:http";
import { randomBytes, createCipheriv, createDecipheriv } from "node:crypto";
import pg from "pg";
import { sha256, verifySecret, executeFlow, claimWebhookUpdate, releaseWebhookUpdate } from "./core.mjs";

const { Pool } = pg;
const PORT = Number(process.env.PORT || 8080);
const DATABASE_URL = process.env.DATABASE_URL;
const PUBLIC_BASE_URL = process.env.PUBLIC_BASE_URL?.replace(/\/$/, "");
const ADMIN_API_KEY = process.env.ADMIN_API_KEY;
const MASTER_KEY = process.env.MASTER_ENCRYPTION_KEY;
if (!DATABASE_URL || !PUBLIC_BASE_URL || !ADMIN_API_KEY || !MASTER_KEY) {
  throw new Error("DATABASE_URL, PUBLIC_BASE_URL, ADMIN_API_KEY and MASTER_ENCRYPTION_KEY are required");
}
const key = Buffer.from(MASTER_KEY, "base64");
if (key.length !== 32) throw new Error("MASTER_ENCRYPTION_KEY must be a base64-encoded 32-byte key");
const pool = new Pool({ connectionString: DATABASE_URL, ssl: process.env.PGSSLMODE === "disable" ? false : { rejectUnauthorized: true } });

function encrypt(value) {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  const data = Buffer.concat([cipher.update(value, "utf8"), cipher.final()]);
  return [iv, cipher.getAuthTag(), data].map(part => part.toString("base64")).join(".");
}
function decrypt(value) {
  const [iv, tag, data] = value.split(".").map(part => Buffer.from(part, "base64"));
  const decipher = createDecipheriv("aes-256-gcm", key, iv);
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(data), decipher.final()]).toString("utf8");
}
async function json(res, status, body) {
  const payload = JSON.stringify(body);
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", "content-length": Buffer.byteLength(payload), "cache-control": "no-store" });
  res.end(payload);
}
async function readBody(req) {
  let raw = "";
  for await (const chunk of req) {
    raw += chunk;
    if (raw.length > 1_000_000) throw new Error("Request body too large");
  }
  return raw ? JSON.parse(raw) : {};
}
async function telegram(token, method, body) {
  const response = await fetch(`https://api.telegram.org/bot${token}/${method}`, {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body),
    signal: AbortSignal.timeout(30_000)
  });
  const result = await response.json();
  if (!response.ok || !result.ok) throw new Error(result.description || "Telegram API request failed");
  return result.result;
}
async function initialize() {
  await pool.query(`
    CREATE TABLE IF NOT EXISTS bots (
      id TEXT PRIMARY KEY,
      username TEXT NOT NULL,
      token_cipher TEXT NOT NULL,
      webhook_secret_hash TEXT NOT NULL,
      flow JSONB NOT NULL DEFAULT '[]'::jsonb,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      last_update_at TIMESTAMPTZ
    )
  `);
  await pool.query(`
    CREATE TABLE IF NOT EXISTS bot_chat_state (
      bot_id TEXT NOT NULL REFERENCES bots(id) ON DELETE CASCADE,
      chat_id TEXT NOT NULL,
      state JSONB NOT NULL DEFAULT '{}'::jsonb,
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      PRIMARY KEY (bot_id, chat_id)
    )
  `);
  await pool.query(`
    CREATE TABLE IF NOT EXISTS telegram_updates (
      bot_id TEXT NOT NULL REFERENCES bots(id) ON DELETE CASCADE,
      update_id BIGINT NOT NULL,
      received_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      processed_at TIMESTAMPTZ,
      PRIMARY KEY (bot_id, update_id)
    )
  `);
}
async function handle(req, res) {
  const url = new URL(req.url, `http://${req.headers.host || "localhost"}`);
  if (req.method === "GET" && url.pathname === "/health") return json(res, 200, { ok: true, service: "telegram-bot-studio-server" });

  const webhook = url.pathname.match(/^\/webhooks\/telegram\/([A-Za-z0-9_-]{1,80})$/);
  if (req.method === "POST" && webhook) {
    const { rows } = await pool.query("SELECT * FROM bots WHERE id=$1", [webhook[1]]);
    const bot = rows[0];
    if (!bot || !verifySecret(req.headers["x-telegram-bot-api-secret-token"], bot.webhook_secret_hash)) {
      return json(res, 401, { error: "Invalid webhook secret" });
    }
    const update = await readBody(req);
    if (!Number.isSafeInteger(update.update_id) || update.update_id < 0) {
      return json(res, 400, { error: "Invalid Telegram update_id" });
    }
    const claimed = await claimWebhookUpdate(pool, bot.id, update.update_id);
    if (!claimed) return json(res, 200, { ok: true, duplicate: true });

    const message = update.message;
    if (message?.chat?.id && typeof message.text === "string") {
      const from = message.from || {};
      const chat = message.chat || {};
      const stateScope = `${chat.id}:${from.id || chat.id}`;
      const variables = {
        username: from.username || from.first_name || "",
        first_name: from.first_name || "",
        last_name: from.last_name || "",
        chat_id: String(chat.id),
        chat_type: chat.type || "",
        chat_title: chat.title || "",
        language_code: from.language_code || "",
        bot_username: bot.username || ""
      };
      const client = await pool.connect();
      try {
        await client.query("BEGIN");
        // Serialize updates for this bot/chat so concurrent webhooks cannot overwrite state.
        await client.query("SELECT pg_advisory_xact_lock(hashtext($1), hashtext($2))", [bot.id, stateScope]);
        const stored = await client.query("SELECT state FROM bot_chat_state WHERE bot_id=$1 AND chat_id=$2 FOR UPDATE",
          [bot.id, stateScope]);
        const execution = executeFlow(message.text, bot.flow, variables, stored.rows[0]?.state || {});
        for (const reply of execution.replies) {
          await telegram(decrypt(bot.token_cipher), "sendMessage", { chat_id: chat.id, text: reply });
        }
        await client.query(
          `INSERT INTO bot_chat_state(bot_id, chat_id, state, updated_at)
           VALUES($1,$2,$3::jsonb,NOW())
           ON CONFLICT(bot_id, chat_id) DO UPDATE SET state=EXCLUDED.state, updated_at=NOW()`,
          [bot.id, stateScope, JSON.stringify(execution.state)]
        );
        await client.query("UPDATE telegram_updates SET processed_at=NOW() WHERE bot_id=$1 AND update_id=$2",
          [bot.id, update.update_id]);
        await client.query("COMMIT");
      } catch (error) {
        await client.query("ROLLBACK").catch(() => {});
        await releaseWebhookUpdate(pool, bot.id, update.update_id);
        throw error;
      } finally {
        client.release();
      }
    } else {
      await pool.query("UPDATE telegram_updates SET processed_at=NOW() WHERE bot_id=$1 AND update_id=$2",
        [bot.id, update.update_id]);
    }
    await pool.query("UPDATE bots SET last_update_at=NOW() WHERE id=$1", [bot.id]);
    return json(res, 200, { ok: true });
  }

  if (!req.headers.authorization || req.headers.authorization !== `Bearer ${ADMIN_API_KEY}`) {
    return json(res, 401, { error: "Unauthorized" });
  }

  if (req.method === "GET" && url.pathname === "/api/bots") {
    const { rows } = await pool.query("SELECT id, username, created_at, last_update_at, flow FROM bots ORDER BY created_at DESC");
    return json(res, 200, { bots: rows });
  }
  if (req.method === "POST" && url.pathname === "/api/bots") {
    const body = await readBody(req);
    if (typeof body.token !== "string" || body.token.length < 20) return json(res, 400, { error: "A valid Telegram bot token is required" });
    const identity = await telegram(body.token, "getMe", {});
    const id = randomBytes(18).toString("base64url");
    const secret = randomBytes(32).toString("base64url");
    const webhookUrl = `${PUBLIC_BASE_URL}/webhooks/telegram/${id}`;
    // Persist the bot first so Telegram cannot deliver to an unknown bot ID.
    await pool.query("INSERT INTO bots(id, username, token_cipher, webhook_secret_hash) VALUES($1,$2,$3,$4)",
      [id, identity.username, encrypt(body.token), sha256(secret)]);
    try {
      await telegram(body.token, "setWebhook", { url: webhookUrl, secret_token: secret, allowed_updates: ["message"] });
    } catch (error) {
      // Roll back the local registration if Telegram rejects the webhook.
      await pool.query("DELETE FROM bots WHERE id=$1", [id]);
      throw error;
    }
    return json(res, 201, { id, username: identity.username, webhookUrl, status: "webhook_registered" });
  }
  const flowRoute = url.pathname.match(/^\/api\/bots\/([A-Za-z0-9_-]{1,80})\/flow$/);
  if (req.method === "PUT" && flowRoute) {
    const body = await readBody(req);
    if (!Array.isArray(body.flow) || body.flow.length > 200) return json(res, 400, { error: "flow must be an array with at most 200 steps" });
    const safeFlow = body.flow.filter(step =>
      step && (
        (step.type === "reply" && typeof step.text === "string" && step.text.length <= 4096) ||
        (step.type === "set_variable" && typeof step.name === "string" &&
          /^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(step.name) &&
          typeof step.value === "string" && step.value.length <= 1000) ||
        ((step.type === "reset_variable" || step.type === "delete_variable") &&
          typeof step.name === "string" && /^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(step.name)) ||
        (step.type === "increment_variable" && typeof step.name === "string" &&
          /^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(step.name) &&
          (step.step === undefined || (Number.isInteger(step.step) && step.step >= -2147483648 && step.step <= 2147483647)))
      ))
      .map(step => {
        if (step.type === "set_variable") return { type: "set_variable", name: step.name, value: step.value };
        if (step.type === "increment_variable") return { type: "increment_variable", name: step.name, step: step.step ?? 1 };
        const conditions = Array.isArray(step.conditions)
          ? step.conditions.filter(condition => condition &&
              ["contains", "equals", "startsWith", "gt", "gte", "lt", "lte"].includes(condition.operator) &&
              (["message", "username", "first_name", "last_name", "chat_id", "chat_type", "chat_title", "language_code", "bot_username"].includes(condition.field || "message") || /^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(condition.field || "")) &&
              typeof condition.value === "string" && condition.value.length > 0 && condition.value.length <= 256)
              .slice(0, 10).map(condition => ({ field: condition.field || "message", operator: condition.operator, value: condition.value }))
          : [];
        return { type: "reply", text: step.text, ...(step.branch === "else" || step.branch === "else_if" ? { branch: step.branch } : {}), ...(conditions.length ? { conditions } : {}),
          ...(typeof step.contains === "string" ? { contains: step.contains.slice(0, 256) } : {}),
          ...(typeof step.equals === "string" ? { equals: step.equals.slice(0, 256) } : {}),
          ...(typeof step.startsWith === "string" ? { startsWith: step.startsWith.slice(0, 256) } : {}) };
      });
    const result = await pool.query("UPDATE bots SET flow=$2::jsonb WHERE id=$1 RETURNING id", [flowRoute[1], JSON.stringify(safeFlow)]);
    if (!result.rowCount) return json(res, 404, { error: "Bot not found" });
    return json(res, 200, { ok: true, steps: safeFlow.length });
  }
  const deleteRoute = url.pathname.match(/^\/api\/bots\/([A-Za-z0-9_-]{1,80})$/);
  if (req.method === "DELETE" && deleteRoute) {
    const { rows } = await pool.query("DELETE FROM bots WHERE id=$1 RETURNING token_cipher", [deleteRoute[1]]);
    if (!rows.length) return json(res, 404, { error: "Bot not found" });
    try { await telegram(decrypt(rows[0].token_cipher), "deleteWebhook", { drop_pending_updates: false }); } catch {}
    return json(res, 200, { ok: true });
  }
  return json(res, 404, { error: "Not found" });
}
const server = http.createServer((req, res) => {
  handle(req, res).catch(error => {
    console.error(error);
    if (!res.headersSent) json(res, 500, { error: "Internal server error" });
    else res.destroy();
  });
});
await initialize();
server.listen(PORT, "0.0.0.0", () => console.log(`Telegram Bot Studio server listening on ${PORT}`));
for (const signal of ["SIGINT", "SIGTERM"]) process.on(signal, async () => {
  server.close();
  await pool.end();
  process.exit(0);
});
