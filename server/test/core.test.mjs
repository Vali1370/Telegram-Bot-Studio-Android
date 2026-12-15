import test from "node:test";
import assert from "node:assert/strict";
import { sha256, verifySecret, buildReply } from "../src/core.mjs";

test("webhook secret is checked using its SHA-256 digest", () => {
  const digest = sha256("a-long-random-secret");
  assert.equal(verifySecret("a-long-random-secret", digest), true);
  assert.equal(verifySecret("wrong-secret", digest), false);
  assert.equal(verifySecret(undefined, digest), false);
});

test("flow returns matching reply and substitutes incoming message", () => {
  const flow = [
    { type: "reply", contains: "hello", text: "Hi! You said: {message}" }
  ];
  assert.equal(buildReply("hello bot", flow), "Hi! You said: hello bot");
  assert.equal(buildReply("goodbye", flow), null);
});

test("flow supports a default reply", () => {
  assert.equal(buildReply("anything", [{ type: "reply", text: "Welcome" }]), "Welcome");
});

test("flow supports equals and startsWith conditions", () => {
  assert.equal(buildReply("HELLO", [{ type: "reply", equals: "hello", text: "Exact match" }]), "Exact match");
  assert.equal(buildReply("hello there", [{ type: "reply", startsWith: "hello", text: "Prefix match" }]), "Prefix match");
  assert.equal(buildReply("goodbye", [{ type: "reply", equals: "hello", text: "No" }]), null);
});


test("webhook update claims are atomic and duplicates are rejected", async () => {
  let inserted = false;
  const db = {
    async query(sql, params) {
      assert.match(sql, /ON CONFLICT\(bot_id, update_id\) DO NOTHING RETURNING update_id/);
      assert.deepEqual(params, ["bot-1", 42]);
      if (inserted) return { rowCount: 0, rows: [] };
      inserted = true;
      return { rowCount: 1, rows: [{ update_id: 42 }] };
    }
  };
  const { claimWebhookUpdate } = await import("../src/core.mjs");
  assert.equal(await claimWebhookUpdate(db, "bot-1", 42), true);
  assert.equal(await claimWebhookUpdate(db, "bot-1", 42), false);
});

test("failed webhook processing can release its update claim for retry", async () => {
  const calls = [];
  const db = { async query(sql, params) { calls.push({ sql, params }); return { rowCount: 1 }; } };
  const { releaseWebhookUpdate } = await import("../src/core.mjs");
  await releaseWebhookUpdate(db, "bot-2", 99);
  assert.match(calls[0].sql, /DELETE FROM telegram_updates/);
  assert.deepEqual(calls[0].params, ["bot-2", 99]);
});
