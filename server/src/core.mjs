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

export function executeFlow(text, flow, variables = {}, initialState = {}) {
  if (typeof text !== "string" || !Array.isArray(flow)) return { replies: [], state: {} };
  const state = Object.fromEntries(Object.entries(initialState || {}).filter(([name, value]) =>
    /^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(name) && typeof value === "string" && value.length <= 1000
  ).slice(0, 50));
  const replies = [];
  let previousConditionMatched = null;
  let activeBranchMatched = null;
  let activeBranchType = null;
  const values = () => ({ message: text, ...(variables && typeof variables === "object" ? variables : {}), ...state });
  for (const step of flow) {
    if (!step || typeof step !== "object") continue;
    if (step.type === "set_variable") {
      const name = step.name;
      if (typeof name !== "string" || !/^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(name) ||
          typeof step.value !== "string" || step.value.length > 1000) continue;
      const available = values();
      const rendered = step.value.replace(/\{([A-Za-z_][A-Za-z0-9_]{0,39})\}/g, (token, key) =>
        Object.prototype.hasOwnProperty.call(available, key) && available[key] != null ? String(available[key]) : token
      );
      state[name] = rendered;
      if (Object.keys(state).length > 50) delete state[Object.keys(state)[0]];
      continue;
    }
    if (step.type === "increment_variable") {
      const name = step.name;
      const increment = step.step === undefined ? 1 : step.step;
      if (typeof name !== "string" || !/^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(name) ||
          !Number.isInteger(increment) || increment < -2147483648 || increment > 2147483647) continue;
      const rawCurrent = state[name] ?? "0";
      const current = /^[+-]?[0-9]+$/.test(rawCurrent) ? Number(rawCurrent) : 0;
      const next = current + increment;
      if (!Number.isSafeInteger(next) || next < -2147483648 || next > 2147483647) continue;
      state[name] = String(next);
      if (Object.keys(state).length > 50) delete state[Object.keys(state)[0]];
      continue;
    }
    if (step.type === "reset_variable" || step.type === "delete_variable") {
      const name = step.name;
      if (typeof name !== "string" || !/^[A-Za-z_][A-Za-z0-9_]{0,39}$/.test(name)) continue;
      if (step.type === "reset_variable") state[name] = "0";
      else delete state[name];
      continue;
    }
    if (step.type !== "reply" || typeof step.text !== "string") continue;
    const conditions = Array.isArray(step.conditions) ? step.conditions : [
      ...(typeof step.contains === "string" ? [{ operator: "contains", value: step.contains }] : []),
      ...(typeof step.equals === "string" ? [{ operator: "equals", value: step.equals }] : []),
      ...(typeof step.startsWith === "string" ? [{ operator: "startsWith", value: step.startsWith }] : [])
    ];
    const conditionsMatch = () => conditions.length > 0 && conditions.every(condition => {
      if (!condition || typeof condition.value !== "string") return false;
      const field = condition.field || "message";
      const available = values();
      const actual = field === "message" ? text : available[field];
      if (typeof actual !== "string") return false;
      const expected = condition.value.toLocaleLowerCase();
      switch (condition.operator) {
        case "contains": return actual.toLocaleLowerCase().includes(expected);
        case "equals": return actual.trim().toLocaleLowerCase() === expected;
        case "startsWith": return actual.trim().toLocaleLowerCase().startsWith(expected);
        case "gt":
        case "gte":
        case "lt":
        case "lte": {
          const numericPattern = /^[+-]?(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?$/;
          if (!numericPattern.test(actual.trim()) || !numericPattern.test(condition.value.trim())) return false;
          const left = Number(actual);
          const right = Number(condition.value);
          if (!Number.isFinite(left) || !Number.isFinite(right)) return false;
          if (condition.operator === "gt") return left > right;
          if (condition.operator === "gte") return left >= right;
          if (condition.operator === "lt") return left < right;
          return left <= right;
        }
        default: return false;
      }
    });
    let matches;
    if (step.branch === "else_if") {
      if (conditions.length > 0) {
        activeBranchMatched = previousConditionMatched === false && conditionsMatch();
        previousConditionMatched = previousConditionMatched === true ? true :
          previousConditionMatched === false ? activeBranchMatched : null;
      } else if (activeBranchType !== "else_if") activeBranchMatched = false;
      activeBranchType = "else_if";
      matches = activeBranchMatched === true;
    } else if (step.branch === "else") {
      if (activeBranchType !== "else") {
        activeBranchMatched = previousConditionMatched === false;
        if (activeBranchMatched) previousConditionMatched = true;
      }
      activeBranchType = "else";
      matches = activeBranchMatched === true;
    } else if (conditions.length > 0) {
      matches = conditionsMatch();
      previousConditionMatched = matches;
      activeBranchMatched = matches;
      activeBranchType = "if";
    } else matches = true;
    if (matches) {
      const available = values();
      replies.push(step.text.replace(/\{([A-Za-z_][A-Za-z0-9_]{0,39})\}/g, (token, key) =>
        Object.prototype.hasOwnProperty.call(available, key) && available[key] != null ? String(available[key]) : token
      ));
    }
  }
  return { replies, state };
}

export function buildReplies(text, flow, variables = {}, initialState = {}) {
  return executeFlow(text, flow, variables, initialState).replies;
}

export function buildReply(text, flow) {
  return buildReplies(text, flow)[0] ?? null;
}

export async function claimWebhookUpdate(db, botId, updateId) {
  const result = await db.query(
    `INSERT INTO telegram_updates(bot_id, update_id)
     VALUES($1,$2)
     ON CONFLICT(bot_id, update_id) DO UPDATE
       SET received_at=NOW()
       WHERE telegram_updates.processed_at IS NULL
         AND telegram_updates.received_at < NOW() - INTERVAL '10 minutes'
     RETURNING update_id`,
    [botId, updateId]
  );
  return result.rowCount === 1;
}

export async function releaseWebhookUpdate(db, botId, updateId) {
  await db.query("DELETE FROM telegram_updates WHERE bot_id=$1 AND update_id=$2", [botId, updateId]);
}
