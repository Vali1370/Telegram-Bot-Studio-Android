package com.telegrambotstudio

/** Deterministic local interpreter for visual workflow previews. */
data class FlowBlock(val id: Long, val kind: String, val title: String, val detail: String)

data class FlowExecutionResult(
    val success: Boolean,
    val reply: String?,
    val trace: List<String>,
    val error: String? = null
)

object FlowEngine {
    fun execute(incomingMessage: String, username: String, blocks: List<FlowBlock>): FlowExecutionResult {
        if (incomingMessage.isBlank()) return FlowExecutionResult(false, null, emptyList(), "Incoming message is empty.")
        if (blocks.none { it.kind == "trigger" }) return FlowExecutionResult(false, null, emptyList(), "Add a trigger block first.")

        val trace = mutableListOf("Trigger: incoming message received.")
        var reply: String? = null

        for (block in blocks) {
            when (block.kind) {
                "trigger" -> Unit
                "condition" -> {
                    val rule = block.detail.trim()
                    val separator = rule.indexOf(':')
                    if (separator > 0) {
                        val operator = rule.substring(0, separator).trim().lowercase()
                        val expected = rule.substring(separator + 1).trim()
                        val passed = when (operator) {
                            "contains" -> expected.isNotEmpty() && incomingMessage.contains(expected, ignoreCase = true)
                            "equals" -> incomingMessage.trim().equals(expected, ignoreCase = true)
                            "startswith" -> expected.isNotEmpty() && incomingMessage.trim().startsWith(expected, ignoreCase = true)
                            else -> return FlowExecutionResult(false, null, trace, "Unknown condition '$operator'. Use contains:, equals: or startsWith:.")
                        }
                        trace += "Condition ${block.title}: ${if (passed) "passed" else "not matched"}."
                        if (!passed) return FlowExecutionResult(true, null, trace)
                    } else {
                        trace += "Condition ${block.title}: no rule configured; treated as informational."
                    }
                }
                "reply" -> {
                    reply = block.detail.replace("{message}", incomingMessage).replace("{username}", username)
                    trace += "Reply block evaluated."
                }
            }
        }
        return FlowExecutionResult(true, reply, trace)
    }
}
