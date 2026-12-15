import test from "node:test";
import assert from "node:assert/strict";
import { sha256, verifySecret, buildReply, buildReplies, executeFlow, claimWebhookUpdate, releaseWebhookUpdate } from "../src/core.mjs";

test("webhook secret is checked using its SHA-256 digest", () => {
  const digest = sha256("a-long-random-secret");
  assert.equal(verifySecret("a-long-random-secret", digest), true);
  assert.equal(verifySecret("wrong-secret", digest), false);
  assert.equal(verifySecret(undefined, digest), false);
});

test("flow returns matching reply and substitutes incoming message", () => {
  const flow = [{ type: "reply", contains: "hello", text: "Hi! You said: {message}" }];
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

test("webhook claims reject active and processed duplicates but can reclaim stale pending updates", async () => {
  const sqlCalls = [];
  let mode = "new";
  const db = {
    async query(sql, params) {
      sqlCalls.push({ sql, params });
      assert.match(sql, /ON CONFLICT\(bot_id, update_id\) DO UPDATE/);
      assert.match(sql, /processed_at IS NULL/);
      assert.match(sql, /received_at < NOW\(\) - INTERVAL '10 minutes'/);
      assert.match(sql, /RETURNING update_id/);
      assert.deepEqual(params, ["bot-1", 42]);
      return { rowCount: mode === "new" || mode === "stale" ? 1 : 0, rows: [] };
    }
  };
  assert.equal(await claimWebhookUpdate(db, "bot-1", 42), true);
  mode = "active";
  assert.equal(await claimWebhookUpdate(db, "bot-1", 42), false);
  mode = "processed";
  assert.equal(await claimWebhookUpdate(db, "bot-1", 42), false);
  mode = "stale";
  assert.equal(await claimWebhookUpdate(db, "bot-1", 42), true);
  assert.equal(sqlCalls.length, 4);
});

test("failed webhook processing can release its update claim for retry", async () => {
  const calls = [];
  const db = { async query(sql, params) { calls.push({ sql, params }); return { rowCount: 1 }; } };
  await releaseWebhookUpdate(db, "bot-2", 99);
  assert.match(calls[0].sql, /DELETE FROM telegram_updates/);
  assert.deepEqual(calls[0].params, ["bot-2", 99]);
});


test("flow evaluates multiple AND conditions and returns every matching reply", async () => {
  const flow = [
    { type: "reply", conditions: [
      { operator: "contains", value: "hello" },
      { operator: "startsWith", value: "hello" }
    ], text: "First {message}" },
    { type: "reply", conditions: [
      { operator: "contains", value: "bot" }
    ], text: "Second" },
    { type: "reply", conditions: [
      { operator: "equals", value: "goodbye" }
    ], text: "Not matched" },
    { type: "reply", text: "Default" }
  ];
  assert.deepEqual(buildReplies("hello bot", flow), ["First hello bot", "Second", "Default"]);
  assert.deepEqual(buildReplies("hello", [
    { type: "reply", conditions: [
      { operator: "contains", value: "hello" },
      { operator: "equals", value: "hello" }
    ], text: "Both match" }
  ]), ["Both match"]);
  assert.deepEqual(buildReplies("hello there", [
    { type: "reply", conditions: [
      { operator: "contains", value: "hello" },
      { operator: "equals", value: "hello" }
    ], text: "Must not match" }
  ]), []);
});


test("flow executes Else reply only when the previous condition fails", () => {
  const flow = [
    { type: "reply", conditions: [{ operator: "contains", value: "hello" }], text: "Greeting" },
    { type: "reply", branch: "else", text: "Fallback" },
    { type: "reply", branch: "else", text: "Please try again" }
  ];
  assert.deepEqual(buildReplies("hello there", flow), ["Greeting"]);
  assert.deepEqual(buildReplies("goodbye", flow), ["Fallback", "Please try again"]);
});


test("flow executes only the first matching If / Else If / Else branch", () => {
  const flow = [
    { type: "reply", conditions: [{ operator: "contains", value: "hello" }], text: "If greeting" },
    { type: "reply", branch: "else_if", conditions: [{ operator: "contains", value: "price" }], text: "Else If price" },
    { type: "reply", branch: "else_if", text: "Second reply in price branch" },
    { type: "reply", branch: "else_if", conditions: [{ operator: "contains", value: "help" }], text: "Else If help" },
    { type: "reply", branch: "else", text: "Fallback" }
  ];
  assert.deepEqual(buildReplies("hello price", flow), ["If greeting"]);
  assert.deepEqual(buildReplies("what is the price?", flow), ["Else If price", "Second reply in price branch"]);
  assert.deepEqual(buildReplies("need help", flow), ["Else If help"]);
  assert.deepEqual(buildReplies("goodbye", flow), ["Fallback"]);
});

test("Else If without a previous failed If branch is not selected", () => {
  const flow = [
    { type: "reply", text: "Default unrelated reply" },
    { type: "reply", branch: "else_if", conditions: [{ operator: "contains", value: "hello" }], text: "Must not run" }
  ];
  assert.deepEqual(buildReplies("hello", flow), ["Default unrelated reply"]);
});


test("flow conditions can match Telegram metadata fields", () => {
  const flow = [{
    type: "reply",
    conditions: [
      { field: "chat_type", operator: "equals", value: "private" },
      { field: "first_name", operator: "startsWith", value: "Sa" }
    ],
    text: "Welcome {first_name}"
  }];
  assert.deepEqual(buildReplies("hello", flow, { chat_type: "private", first_name: "Sara" }), ["Welcome Sara"]);
  assert.deepEqual(buildReplies("hello", flow, { chat_type: "group", first_name: "Sara" }), []);
});

test("flow renders known dynamic Telegram placeholders and preserves unknown ones", () => {
  const flow = [{ type: "reply", text: "Hello {first_name} (@{username}), your message was: {message}. Chat {chat_id}; bot @{bot_username}; unknown {custom}." }];
  assert.deepEqual(buildReplies("Hi bot", flow, {
    first_name: "Sara", username: "sara_1", chat_id: 12345, bot_username: "sample_bot"
  }), ["Hello Sara (@sara_1), your message was: Hi bot. Chat 12345; bot @sample_bot; unknown {custom}."]);
});

test("server executes Set Variable blocks and persists isolated state between updates", () => {
  const flow = [
    { type: "set_variable", name: "visits", value: "{visits}1" },
    { type: "reply", conditions: [{ field: "visits", operator: "startsWith", value: "1" }], text: "Visit {visits}: {first_name}" }
  ];
  const first = executeFlow("hello", flow, { first_name: "Sara" }, { visits: "" });
  assert.deepEqual(first.replies, ["Visit 1: Sara"]);
  assert.deepEqual(first.state, { visits: "1" });
  const second = executeFlow("again", flow, { first_name: "Sara" }, first.state);
  assert.deepEqual(second.replies, ["Visit 11: Sara"]);
  assert.deepEqual(second.state, { visits: "11" });
  const otherChat = executeFlow("hello", [{ type: "reply", text: "{visits}" }], {}, {});
  assert.deepEqual(otherChat.replies, ["{visits}"]);
});

test("server increment_variable creates, increments and persists bounded counters", () => {
  const flow = [
    { type: "increment_variable", name: "visits" },
    { type: "increment_variable", name: "points", step: 5 },
    { type: "reply", text: "Visits {visits}; points {points}" }
  ];
  const first = executeFlow("hello", flow);
  assert.deepEqual(first.replies, ["Visits 1; points 5"]);
  assert.deepEqual(first.state, { visits: "1", points: "5" });
  const second = executeFlow("again", flow, {}, first.state);
  assert.deepEqual(second.replies, ["Visits 2; points 10"]);
  assert.deepEqual(second.state, { visits: "2", points: "10" });
});

test("server increment_variable ignores invalid steps and prevents integer overflow", () => {
  const invalid = executeFlow("hello", [{ type: "increment_variable", name: "count", step: 1.5 }]);
  assert.deepEqual(invalid.state, {});
  const overflow = executeFlow("hello", [{ type: "increment_variable", name: "count", step: 1 }], {}, { count: "2147483647" });
  assert.deepEqual(overflow.state, { count: "2147483647" });
});

test("server Set Variable validates names and bounds state", () => {
  const result = executeFlow("hello", [
    { type: "set_variable", name: "invalid-name", value: "x" },
    { type: "set_variable", name: "too_long", value: "x".repeat(1001) }
  ], {}, {});
  assert.deepEqual(result.state, {});
});

test("server reset_variable and delete_variable update persistent state", () => {
  const flow = [
    { type: "reset_variable", name: "visits" },
    { type: "delete_variable", name: "temporary" },
    { type: "reply", text: "visits={visits}; temporary={temporary}" }
  ];
  const result = executeFlow("hello", flow, {}, { visits: "9", temporary: "remove" });
  assert.deepEqual(result.state, { visits: "0" });
  assert.deepEqual(result.replies, ["visits=0; temporary={temporary}"]);
});

test("flow compares numeric user state with gt gte lt and lte operators", () => {
  const cases = [
    ["gt", "6", true], ["gt", "5", false],
    ["gte", "5", true], ["gte", "4", false],
    ["lt", "4", true], ["lt", "5", false],
    ["lte", "5", true], ["lte", "6", false]
  ];
  for (const [operator, threshold, expected] of cases) {
    const flow = [{ type: "reply", conditions: [{ field: "visits", operator, value: "5" }], text: "OK" }];
    assert.equal(buildReplies("hello", flow, {}, { visits: threshold }).length > 0, expected, operator + " threshold " + threshold);
  }
  const invalid = [{ type: "reply", conditions: [{ field: "visits", operator: "gte", value: "5" }], text: "OK" }];
  assert.deepEqual(buildReplies("hello", invalid, {}, { visits: "many" }), []);
});
