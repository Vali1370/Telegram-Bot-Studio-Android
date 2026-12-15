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
    private data class Rule(val operator: String, val expected: String)

    private fun parseRule(detail: String): Rule? {
        val separator = detail.indexOf(':')
        if (separator <= 0) return null
        val operator = detail.substring(0, separator).trim().lowercase()
        val expected = detail.substring(separator + 1).trim()
        require(operator in setOf("contains", "equals", "startswith")) {
            "Unknown condition '$operator'. Use contains:, equals: or startsWith:."
        }
        require(expected.isNotEmpty()) { "Condition value cannot be empty." }
        return Rule(operator, expected)
    }

    private fun matches(message: String, rule: Rule): Boolean = when (rule.operator) {
        "contains" -> message.contains(rule.expected, ignoreCase = true)
        "equals" -> message.trim().equals(rule.expected, ignoreCase = true)
        "startswith" -> message.trim().startsWith(rule.expected, ignoreCase = true)
        else -> false
    }

    fun execute(incomingMessage: String, username: String, blocks: List<FlowBlock>): FlowExecutionResult {
        if (incomingMessage.isBlank()) return FlowExecutionResult(false, emptyList(), emptyList(), "Incoming message is empty.")
        if (blocks.none { it.kind == "trigger" }) return FlowExecutionResult(false, emptyList(), emptyList(), "Add a trigger block first.")
        val trace = mutableListOf("Trigger: incoming message received.")
        val replies = mutableListOf<String>()
        val pendingRules = mutableListOf<Rule>()
        var lastConditionMatched: Boolean? = null
        var elseNextReply = false
        for (block in blocks) {
            when (block.kind) {
                "trigger" -> Unit
                "condition" -> try {
                    val rule = parseRule(block.detail)
                    if (rule == null) trace += "Condition ${block.title}: no rule configured; ignored."
                    else {
                        pendingRules += rule
                        trace += "Condition ${block.title}: queued for the next reply (AND)."
                    }
                } catch (error: IllegalArgumentException) {
                    return FlowExecutionResult(false, replies, trace, error.message)
                }
                "else" -> {
                    elseNextReply = true
                    trace += "Else branch: the next reply runs only when the previous condition failed."
                }
                "reply" -> {
                    val hasConditions = pendingRules.isNotEmpty()
                    val passed = when {
                        elseNextReply -> lastConditionMatched == false
                        hasConditions -> pendingRules.all { matches(incomingMessage, it) }
                        else -> true
                    }
                    if (elseNextReply && lastConditionMatched == null) {
                        trace += "Else branch skipped: no previous condition result."
                    } else {
                        trace += if (passed) "Reply block matched." else "Reply block skipped: branch condition did not match."
                    }
                    if (passed) replies += block.detail.replace("{message}", incomingMessage).replace("{username}", username)
                    if (hasConditions && !elseNextReply) lastConditionMatched = passed
                    pendingRules.clear()
                    elseNextReply = false
                }
            }
        }
        if (pendingRules.isNotEmpty()) trace += "Warning: condition block(s) at the end have no following reply."
        if (elseNextReply) trace += "Warning: Else block has no following Reply block."
        trace += "Workflow produced ${replies.size} reply message(s)."
        return FlowExecutionResult(true, replies, trace)
    }
}
