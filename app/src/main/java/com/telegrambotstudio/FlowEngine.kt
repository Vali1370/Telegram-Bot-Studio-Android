package com.telegrambotstudio

/** Deterministic local interpreter for visual workflow previews and on-device polling. */
data class FlowBlock(val id: Long, val kind: String, val title: String, val detail: String, val attachmentPath: String = "")

data class FlowExecutionResult(
    val success: Boolean,
    val replies: List<String>,
    val trace: List<String>,
    val error: String? = null,
    val userState: Map<String, String> = emptyMap(),
    val replyMarkups: List<String?> = emptyList(),
    val replyAttachments: List<String?> = emptyList()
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
        require(operator in setOf("contains", "equals", "startswith", "gt", "gte", "lt", "lte")) {
            "Unknown condition '$operator'. Use contains:, equals: or startsWith:."
        }
        require(expected.isNotEmpty()) { "Condition value cannot be empty." }
        return Rule(field, operator, expected)
    }

    private fun matches(message: String, rule: Rule, variables: Map<String, String>, userState: Map<String, String>): Boolean {
        val actual = if (rule.field == "message") message else userState[rule.field] ?: variables[rule.field] ?: return false
        return when (rule.operator) {
            "contains" -> actual.contains(rule.expected, ignoreCase = true)
            "equals" -> actual.trim().equals(rule.expected, ignoreCase = true)
            "startswith" -> actual.trim().startsWith(rule.expected, ignoreCase = true)
            "gt", "gte", "lt", "lte" -> {
                val left = actual.trim().toDoubleOrNull()
                val right = rule.expected.trim().toDoubleOrNull()
                if (left == null || right == null) false else when (rule.operator) {
                    "gt" -> left > right
                    "gte" -> left >= right
                    "lt" -> left < right
                    else -> left <= right
                }
            }
            else -> false
        }
    }

    /** Validate editable workflows before preview, polling or remote sync. */
    fun validate(blocks: List<FlowBlock>): List<String> {
        val problems = mutableListOf<String>()
        if (blocks.isEmpty()) return listOf("Add a trigger and at least one action.")
        val seenIds = mutableSetOf<Long>()
        val supportedKinds = setOf("trigger", "reply", "condition", "else_if", "else", "keyboard",
            "set_variable", "increment_variable", "reset_variable", "delete_variable")
        if (blocks.firstOrNull()?.kind != "trigger") problems += "The first block must be the incoming-message trigger."
        if (blocks.count { it.kind == "trigger" } != 1) problems += "A workflow must contain exactly one trigger block."
        blocks.forEachIndexed { index, block ->
            if (!seenIds.add(block.id)) problems += "Block #${index + 1} has a duplicate ID (${block.id})."
            if (block.kind !in supportedKinds) {
                problems += "Block '${block.title}' uses unsupported type '${block.kind}'."
                return@forEachIndexed
            }
            when (block.kind) {
                "reply" -> if (block.detail.isBlank() && block.attachmentPath.isBlank()) problems += "Reply block '${block.title}' needs text or an attachment."
                "keyboard" -> try {
                    val markup = org.json.JSONObject(block.detail)
                    val replyRows = markup.optJSONArray("keyboard")
                    val inlineRows = markup.optJSONArray("inline_keyboard")
                    if ((replyRows == null) == (inlineRows == null)) {
                        problems += "Keyboard '${block.title}' must contain exactly one keyboard or inline_keyboard array."
                    } else {
                        val rows = replyRows ?: inlineRows!!
                        var count = 0
                        for (rowIndex in 0 until rows.length()) {
                            val row = rows.optJSONArray(rowIndex)
                            if (row == null || row.length() == 0) {
                                problems += "Keyboard '${block.title}' contains an empty or invalid row."
                                continue
                            }
                            for (buttonIndex in 0 until row.length()) {
                                count++
                                val button = row.optJSONObject(buttonIndex)
                                if (replyRows != null) {
                                    if (button == null || button.optString("text").isBlank()) problems += "Reply keyboard buttons need non-empty text."
                                } else {
                                    val text = button?.optString("text").orEmpty()
                                    val callback = button?.optString("callback_data").orEmpty()
                                    val url = button?.optString("url").orEmpty()
                                    if (text.isBlank() || (callback.isBlank() && url.isBlank())) problems += "Inline buttons need text and callback_data or url."
                                    if (callback.toByteArray(Charsets.UTF_8).size !in 1..64 && callback.isNotBlank()) problems += "Inline callback_data must be 1–64 bytes."
                                    if (url.isNotBlank() && !url.startsWith("https://") && !url.startsWith("http://")) problems += "Inline button URLs must use HTTP or HTTPS."
                                }
                            }
                        }
                        if (count !in 1..100) problems += "A keyboard must contain 1–100 buttons."
                    }
                } catch (_: Exception) {
                    problems += "Keyboard '${block.title}' must contain valid Telegram reply_markup JSON."
                }
                "condition", "else_if" -> try {
                    val rule = parseRule(block.detail)
                        ?: throw IllegalArgumentException("Condition is missing an operator or value.")
                    if (rule.operator in setOf("gt", "gte", "lt", "lte") && rule.expected.toDoubleOrNull() == null) {
                        problems += "Numeric condition '${block.title}' must use a numeric value."
                    }
                } catch (error: IllegalArgumentException) {
                    problems += "Condition '${block.title}': ${error.message ?: "invalid rule"}"
                }
                "set_variable" -> {
                    val split = block.detail.indexOf('=')
                    val name = if (split > 0) block.detail.substring(0, split).trim() else ""
                    val value = if (split > 0) block.detail.substring(split + 1) else ""
                    if (split <= 0 || !name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                        problems += "Save Variable '${block.title}' must use name=value with a valid variable name."
                    } else if (value.length > 1000) problems += "Variable value in '${block.title}' exceeds 1000 characters."
                }
                "increment_variable" -> {
                    val parts = block.detail.trim().split('=', limit = 2)
                    if (!parts[0].matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                        problems += "Counter '${block.title}' has an invalid variable name."
                    } else if (parts.size == 2 && parts[1].trim().toIntOrNull() == null) {
                        problems += "Counter '${block.title}' step must be a whole number."
                    }
                }
                "reset_variable", "delete_variable" -> if (!block.detail.trim().matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                    problems += "Variable action '${block.title}' has an invalid variable name."
                }
            }
        }
        if (blocks.none { it.kind == "reply" }) problems += "Add at least one Reply block."
        blocks.forEachIndexed { index, block ->
            if (block.kind == "keyboard" && blocks.drop(index + 1).none { it.kind == "reply" }) {
                problems += "Keyboard '${block.title}' has no following Reply block. Move it before the reply it should decorate."
            }
        }
        return problems
    }

    private fun normalizeKeyboardPlacement(blocks: List<FlowBlock>): List<FlowBlock> {
        val normalized = blocks.toMutableList()
        for (index in normalized.indices.reversed()) {
            if (normalized[index].kind != "keyboard" ||
                normalized.drop(index + 1).any { it.kind == "reply" }) continue
            val previousReply = (index - 1 downTo 0).firstOrNull { normalized[it].kind == "reply" }
            if (previousReply != null) {
                val keyboard = normalized.removeAt(index)
                normalized.add(previousReply, keyboard)
            }
        }
        return normalized
    }

    fun execute(
        incomingMessage: String,
        username: String,
        blocks: List<FlowBlock>,
        variables: Map<String, String> = emptyMap(),
        userState: Map<String, String> = emptyMap()
    ): FlowExecutionResult {
        if (incomingMessage.isBlank()) return FlowExecutionResult(false, emptyList(), emptyList(), "Incoming message is empty.")
        // Older app versions appended a keyboard after the last reply. Recover that
        // common layout automatically so the existing reply receives its buttons.
        val executableBlocks = normalizeKeyboardPlacement(blocks)
        val validationErrors = validate(executableBlocks)
        if (validationErrors.isNotEmpty()) {
            return FlowExecutionResult(false, emptyList(), emptyList(), validationErrors.joinToString("\n"))
        }
        val trace = mutableListOf("Trigger: incoming message received.")
        val state = userState.filterKeys { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}")) }.toMutableMap()
        fun templateValues() = linkedMapOf("message" to incomingMessage, "username" to username).apply { putAll(variables); putAll(state) }
        val replies = mutableListOf<String>()
        val replyMarkups = mutableListOf<String?>()
        val replyAttachments = mutableListOf<String?>()
        var pendingMarkup: String? = null
        val pendingRules = mutableListOf<Rule>()
        var lastConditionMatched: Boolean? = null
        var branchReplyGate: Boolean? = null
        for (block in executableBlocks) {
            when (block.kind) {
                "trigger" -> Unit
                "keyboard" -> {
                    pendingMarkup = block.detail
                    trace += "Keyboard attached to the next matching reply."
                }
                "set_variable" -> {
                    val split = block.detail.indexOf('=')
                    if (split <= 0) return FlowExecutionResult(false, replies, trace, "Use variable syntax name=value.", state.toMap())
                    val name = block.detail.substring(0, split).trim()
                    if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                        return FlowExecutionResult(false, replies, trace, "Variable name must use letters, numbers and underscores (max 40).", state.toMap())
                    }
                    val rawValue = block.detail.substring(split + 1)
                    var value = rawValue
                    templateValues().forEach { (key, replacement) -> value = value.replace("{$key}", replacement) }
                    if (value.length > 1000) return FlowExecutionResult(false, replies, trace, "Variable value is too long (max 1000).", state.toMap())
                    state[name] = value
                    while (state.size > 50) state.remove(state.keys.first())
                    trace += "Variable '$name' updated."
                }
                "increment_variable" -> {
                    val parts = block.detail.trim().split('=', limit = 2)
                    val name = parts[0].trim()
                    if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                        return FlowExecutionResult(false, replies, trace, "Variable name must use letters, numbers and underscores (max 40).", state.toMap())
                    }
                    val step = if (parts.size == 2) parts[1].trim().toIntOrNull()
                        ?: return FlowExecutionResult(false, replies, trace, "Increment step must be a whole number.", state.toMap()) else 1
                    val current = state[name]?.toIntOrNull() ?: 0
                    val next = try { Math.addExact(current, step) } catch (_: ArithmeticException) {
                        return FlowExecutionResult(false, replies, trace, "Counter value is out of range.", state.toMap())
                    }
                    state[name] = next.toString()
                    while (state.size > 50) state.remove(state.keys.first())
                    trace += "Counter '$name' changed to $next."
                }
                "reset_variable" -> {
                    val name = block.detail.trim()
                    if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                        return FlowExecutionResult(false, replies, trace, "Invalid variable name.", state.toMap())
                    }
                    state[name] = "0"
                    trace += "Variable '$name' reset to zero."
                }
                "delete_variable" -> {
                    val name = block.detail.trim()
                    if (!name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,39}"))) {
                        return FlowExecutionResult(false, replies, trace, "Invalid variable name.", state.toMap())
                    }
                    state.remove(name)
                    trace += "Variable '$name' deleted."
                }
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
                    return FlowExecutionResult(false, replies, trace, error.message, state.toMap())
                }
                "else_if" -> try {
                    val rule = parseRule(block.detail)
                        ?: throw IllegalArgumentException("Else If requires a condition such as contains:word.")
                    val allowed = lastConditionMatched == false && matches(incomingMessage, rule, variables, state)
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
                        pendingRules.all { matches(incomingMessage, it, variables, state) }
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
                        val values = templateValues()
                        var rendered = block.detail
                        values.forEach { (key, value) -> rendered = rendered.replace("{$key}", value) }
                        replies += rendered
                        replyMarkups += pendingMarkup
                        replyAttachments += block.attachmentPath.takeIf { it.isNotBlank() }
                        pendingMarkup = null
                    }
                    pendingRules.clear()
                }
            }
        }
        if (pendingRules.isNotEmpty()) trace += "Warning: condition block(s) at the end have no following reply."
        trace += "Workflow produced ${replies.size} reply message(s)."
        return FlowExecutionResult(true, replies, trace, userState = state.toMap(), replyMarkups = replyMarkups, replyAttachments = replyAttachments)
    }
}
