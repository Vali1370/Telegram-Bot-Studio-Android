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
