package com.telegrambotstudio

/** Deterministic local interpreter for visual workflow previews and on-device polling. */
data class FlowBlock(val id: Long, val kind: String, val title: String, val detail: String)

data class FlowExecutionResult(
    val success: Boolean,
    val replies: List<String>,
    val trace: List<String>,
    val error: String? = null
) {
    val reply: String? get() = replies.lastOrNull()
}

object FlowEngine {
    private data class Rule(val field: String, val operator: String, val expected: String)

    private fun parseRule(detail: String): Rule? {
        val parts = detail.split(':', limit = 3)
        if (parts.size < 2) return null
        val field = if (parts.size == 3) parts[0].trim().lowercase() else "message"
        val operator = if (parts.size == 3) parts[1].trim().lowercase() else parts[0].trim().lowercase()
        val expected = parts.last().trim()
        require(field == "message" || field.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) { "Invalid condition field '$field'." }
        require(operator in setOf("contains", "equals", "startswith")) {
            "Unknown condition '$operator'. Use contains:, equals: or startsWith:."
        }
        require(expected.isNotEmpty()) { "Condition value cannot be empty." }
        return Rule(field, operator, expected)
    }

    private fun matches(message: String, rule: Rule, variables: Map<String, String>): Boolean {
        val actual = if (rule.field == "message") message else variables[rule.field] ?: return false
        return when (rule.operator) {
            "contains" -> actual.contains(rule.expected, ignoreCase = true)
            "equals" -> actual.trim().equals(rule.expected, ignoreCase = true)
            "startswith" -> actual.trim().startsWith(rule.expected, ignoreCase = true)
            else -> false
        }
    }

    fun execute(
        incomingMessage: String,
        username: String,
        blocks: List<FlowBlock>,
        variables: Map<String, String> = emptyMap()
    ): FlowExecutionResult {
        if (incomingMessage.isBlank()) return FlowExecutionResult(false, emptyList(), emptyList(), "Incoming message is empty.")
        if (blocks.none { it.kind == "trigger" }) return FlowExecutionResult(false, emptyList(), emptyList(), "Add a trigger block first.")
        val trace = mutableListOf("Trigger: incoming message received.")
        val replies = mutableListOf<String>()
        val pendingRules = mutableListOf<Rule>()
        var lastConditionMatched: Boolean? = null
        var branchReplyGate: Boolean? = null
        for (block in blocks) {
            when (block.kind) {
                "trigger" -> Unit
                "condition" -> try {
                    branchReplyGate = null
                    if (pendingRules.isEmpty()) lastConditionMatched = null
                    val rule = parseRule(block.detail)
                    if (rule == null) trace += "Condition ${block.title}: no rule configured; ignored."
                    else {
                        pendingRules += rule
                        trace += "Condition ${block.title}: queued for the next reply (AND)."
                    }
                } catch (error: IllegalArgumentException) {
                    return FlowExecutionResult(false, replies, trace, error.message)
                }
                "else_if" -> try {
                    val rule = parseRule(block.detail)
                        ?: throw IllegalArgumentException("Else If requires a condition such as contains:word.")
                    val allowed = lastConditionMatched == false && matches(incomingMessage, rule, variables)
                    lastConditionMatched = when (lastConditionMatched) {
                        true -> true
                        false -> allowed
                        null -> null
                    }
                    branchReplyGate = allowed
                    trace += "Else If branch: ${if (allowed) "matched" else "not selected"}."
                } catch (error: IllegalArgumentException) {
                    return FlowExecutionResult(false, replies, trace, error.message)
                }
                "else" -> {
                    val allowed = lastConditionMatched == false
                    if (allowed) lastConditionMatched = true
                    branchReplyGate = allowed
                    trace += "Else branch: ${if (allowed) "selected" else "skipped"}."
                }
                "reply" -> {
                    val hasConditions = pendingRules.isNotEmpty()
                    val passed = branchReplyGate ?: if (hasConditions) {
                        pendingRules.all { matches(incomingMessage, it, variables) }
                    } else true
                    if (branchReplyGate == null && hasConditions) {
                        lastConditionMatched = passed
                        trace += if (passed) "If condition matched." else "If condition did not match."
                    } else if (branchReplyGate == null) {
                        trace += "Unconditional reply."
                    } else {
                        trace += if (passed) "Branch reply matched." else "Branch reply skipped."
                    }
                    if (passed) {
                        val values = linkedMapOf("message" to incomingMessage, "username" to username)
                        variables.forEach { (key, value) ->
                            if (key.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) values[key] = value
                        }
                        var rendered = block.detail
                        values.forEach { (key, value) -> rendered = rendered.replace("{$key}", value) }
                        replies += rendered
                    }
                    pendingRules.clear()
                }
            }
        }
        if (pendingRules.isNotEmpty()) trace += "Warning: condition block(s) at the end have no following reply."
        trace += "Workflow produced ${replies.size} reply message(s)."
        return FlowExecutionResult(true, replies, trace)
    }
}
