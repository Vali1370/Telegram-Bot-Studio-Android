package com.telegrambotstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowEngineTest {
    @Test
    fun telegramWebhookConflictDetectionMatchesActualBotApiErrors() {
        assertTrue(isTelegramPollingConflict(
            "Conflict: can't use getUpdates method while webhook is active; use deleteWebhook to delete the webhook first"
        ))
        assertTrue(isTelegramPollingConflict(
            "Conflict: terminated by other getUpdates request; make sure that only one bot instance is running"
        ))
        assertFalse(isTelegramPollingConflict("Unauthorized"))
        assertFalse(isTelegramPollingConflict("Bad Request: chat not found"))
    }

    @Test
    fun validationRejectsUnknownBlocksDuplicateIdsAndMissingTrigger() {
        val errors = FlowEngine.validate(listOf(
            FlowBlock(1, "reply", "First", "Hello"),
            FlowBlock(1, "mystery_action", "Unknown", "")
        ))
        assertTrue(errors.any { it.contains("first block") })
        assertTrue(errors.any { it.contains("exactly one trigger") })
        assertTrue(errors.any { it.contains("duplicate ID") })
        assertTrue(errors.any { it.contains("unsupported type") })
    }

    @Test
    fun validationRejectsMalformedConditionsAndEmptyReplies() {
        val errors = FlowEngine.validate(listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "condition", "Bad condition", "gte:not-a-number"),
            FlowBlock(3, "reply", "Empty reply", "  ")
        ))
        assertTrue(errors.any { it.contains("Numeric condition") })
        assertTrue(errors.any { it.contains("needs text or an attachment") })
    }

    @Test
    fun attachmentOnlyReplyIsValidAndReturnedWithItsAttachmentPath() {
        val attachment = "/data/user/0/com.telegrambotstudio/files/workflow_media/photo.jpg"
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "reply", "Photo reply", "", attachment)
        )

        assertTrue(FlowEngine.validate(blocks).isEmpty())
        val result = FlowEngine.execute("send photo", "alex", blocks)

        assertTrue(result.success)
        assertEquals(listOf(""), result.replies)
        assertEquals(listOf(attachment), result.replyAttachments)
    }

    @Test
    fun validationRejectsInvalidVariableAndCounterConfiguration() {
        val errors = FlowEngine.validate(listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "set_variable", "Bad variable", "1bad=value"),
            FlowBlock(3, "increment_variable", "Bad counter", "visits=1.5"),
            FlowBlock(4, "reply", "Reply", "Done")
        ))
        assertTrue(errors.any { it.contains("name=value") })
        assertTrue(errors.any { it.contains("whole number") })
    }

    @Test
    fun executeFailsClosedWhenWorkflowContainsUnknownBlock() {
        val result = FlowEngine.execute("hello", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "untrusted", "Unknown", ""),
            FlowBlock(3, "reply", "Reply", "Hello")
        ))
        assertFalse(result.success)
        assertTrue(result.replies.isEmpty())
        assertTrue(result.error?.contains("unsupported type") == true)
    }

    @Test
    fun matchingContainsConditionProducesTemplatedReply() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming message", ""),
            FlowBlock(2, "condition", "Has greeting", "contains:hello"),
            FlowBlock(3, "reply", "Greeting", "Hi {username}, you said: {message}")
        )

        val result = FlowEngine.execute("Hello there", "alex", blocks)

        assertTrue(result.success)
        assertEquals("Hi alex, you said: Hello there", result.reply)
    }

    @Test
    fun nonMatchingConditionStopsBeforeReply() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming message", ""),
            FlowBlock(2, "condition", "Has greeting", "contains:hello"),
            FlowBlock(3, "reply", "Greeting", "Welcome")
        )

        val result = FlowEngine.execute("Goodbye", "alex", blocks)

        assertTrue(result.success)
        assertNull(result.reply)
        assertTrue(result.trace.any { it.contains("not match") })
    }

    @Test
    fun multipleConditionsAreAndedAndAllMatchingRepliesAreProduced() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming message", ""),
            FlowBlock(2, "condition", "Contains hello", "contains:hello"),
            FlowBlock(3, "condition", "Starts with hello", "startsWith:hello"),
            FlowBlock(4, "reply", "Greeting", "Hello {username}"),
            FlowBlock(5, "condition", "Contains bot", "contains:bot"),
            FlowBlock(6, "reply", "Bot response", "You said {message}"),
            FlowBlock(7, "reply", "Default response", "Thanks")
        )

        val result = FlowEngine.execute("hello bot", "alex", blocks)

        assertTrue(result.success)
        assertEquals(listOf("Hello alex", "You said hello bot", "Thanks"), result.replies)
    }

    @Test
    fun failedConditionSkipsOnlyItsNextReply() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming message", ""),
            FlowBlock(2, "condition", "Contains hello", "contains:hello"),
            FlowBlock(3, "reply", "Greeting", "Hello"),
            FlowBlock(4, "reply", "Fallback", "Fallback")
        )
        val result = FlowEngine.execute("goodbye", "alex", blocks)
        assertEquals(listOf("Fallback"), result.replies)
    }


    @Test
    fun elseBranchRunsOnlyWhenPreviousConditionFails() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming message", ""),
            FlowBlock(2, "condition", "Contains hello", "contains:hello"),
            FlowBlock(3, "reply", "Greeting", "Hello"),
            FlowBlock(4, "else", "Else branch", ""),
            FlowBlock(5, "reply", "Fallback", "Fallback"),
            FlowBlock(6, "reply", "Fallback detail", "Please try again")
        )

        val matching = FlowEngine.execute("hello there", "alex", blocks)
        assertEquals(listOf("Hello"), matching.replies)

        val notMatching = FlowEngine.execute("goodbye", "alex", blocks)
        assertEquals(listOf("Fallback", "Please try again"), notMatching.replies)
    }

    @Test
    fun workflowWithoutTriggerIsRejected() {
        val result = FlowEngine.execute("Hello", "alex", listOf(FlowBlock(1, "reply", "Reply", "Hi")))

        assertFalse(result.success)
        assertNull(result.reply)
    }
    
    @Test
    fun onlyFirstMatchingIfElseIfElseBranchRuns() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "condition", "If", "contains:hello"),
            FlowBlock(3, "reply", "Greeting", "Hello"),
            FlowBlock(4, "else_if", "Else If price", "contains:price"),
            FlowBlock(5, "reply", "Price", "Pricing info"),
            FlowBlock(6, "reply", "Price detail", "More pricing"),
            FlowBlock(7, "else_if", "Else If help", "contains:help"),
            FlowBlock(8, "reply", "Help", "Help info"),
            FlowBlock(9, "else", "Else", ""),
            FlowBlock(10, "reply", "Fallback", "Fallback")
        )
        assertEquals(listOf("Hello"), FlowEngine.execute("hello price", "user", blocks).replies)
        assertEquals(listOf("Pricing info", "More pricing"), FlowEngine.execute("what is the price?", "user", blocks).replies)
        assertEquals(listOf("Help info"), FlowEngine.execute("need help", "user", blocks).replies)
        assertEquals(listOf("Fallback"), FlowEngine.execute("goodbye", "user", blocks).replies)
    }

    
    @Test
    fun conditionsCanMatchTelegramMetadataFields() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "condition", "Private chat", "chat_type:equals:private"),
            FlowBlock(3, "condition", "First name", "first_name:startsWith:Sa"),
            FlowBlock(4, "reply", "Welcome", "Welcome {first_name}")
        )
        val result = FlowEngine.execute("hello", "sara", blocks,
            mapOf("chat_type" to "private", "first_name" to "Sara"))
        assertEquals(listOf("Welcome Sara"), result.replies)
        assertTrue(FlowEngine.execute("hello", "sara", blocks,
            mapOf("chat_type" to "group", "first_name" to "Sara")).replies.isEmpty())
    }

    @Test
    fun replyRendersDynamicTelegramVariables() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "reply", "Greeting", "Hello {first_name} (@{username}), chat {chat_id}, bot @{bot_username}; {message}")
        )
        val result = FlowEngine.execute(
            "Hello bot", "sara",
            blocks,
            mapOf("first_name" to "Sara", "chat_id" to "12345", "bot_username" to "sample_bot")
        )
        assertEquals(
            listOf("Hello Sara (@sara), chat 12345, bot @sample_bot; Hello bot"),
            result.replies
        )
    }


    @Test
    fun incrementVariableCreatesAndUpdatesPersistentIntegerCounters() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "increment_variable", "Visits", "visits"),
            FlowBlock(3, "increment_variable", "Points", "points=5"),
            FlowBlock(4, "reply", "Show counters", "Visits {visits}; points {points}")
        )
        val first = FlowEngine.execute("hello", "alex", blocks)
        assertEquals(listOf("Visits 1; points 5"), first.replies)
        assertEquals(mapOf("visits" to "1", "points" to "5"), first.userState)
        val second = FlowEngine.execute("again", "alex", blocks, userState = first.userState)
        assertEquals(listOf("Visits 2; points 10"), second.replies)
    }

    @Test
    fun incrementVariableRejectsInvalidStepsAndProtectsAgainstOverflow() {
        val invalid = FlowEngine.execute("hello", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""), FlowBlock(2, "increment_variable", "Bad", "count=1.5")
        ))
        assertFalse(invalid.success)
        val overflow = FlowEngine.execute("hello", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""), FlowBlock(2, "increment_variable", "Overflow", "count=1")
        ), userState = mapOf("count" to "2147483647"))
        assertFalse(overflow.success)
    }

    @Test
    fun resetAndDeleteVariableUpdatePersistentUserState() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "reset_variable", "Reset visits", "visits"),
            FlowBlock(3, "delete_variable", "Delete temp", "temp"),
            FlowBlock(4, "reply", "Show state", "visits={visits}; temp={temp}")
        )
        val result = FlowEngine.execute(
            "hello", "alex", blocks,
            userState = mapOf("visits" to "12", "temp" to "keep")
        )
        assertEquals("0", result.userState["visits"])
        assertFalse(result.userState.containsKey("temp"))
        assertEquals(listOf("visits=0; temp={temp}"), result.replies)
    }

    @Test
    fun numericConditionsComparePersistentVariables() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "condition", "Minimum visits", "visits:gte:5"),
            FlowBlock(3, "reply", "Qualified", "You have {visits} visits")
        )
        val matched = FlowEngine.execute("hello", "alex", blocks, userState = mapOf("visits" to "5"))
        assertEquals(listOf("You have 5 visits"), matched.replies)
        val notMatched = FlowEngine.execute("hello", "alex", blocks, userState = mapOf("visits" to "4"))
        assertTrue(notMatched.replies.isEmpty())
        val invalidNumber = FlowEngine.execute("hello", "alex", blocks, userState = mapOf("visits" to "many"))
        assertTrue(invalidNumber.replies.isEmpty())
    }


    @Test
    fun replyKeyboardIsAttachedToTheNextMatchingReply() {
        val markup = """{"keyboard":[[{"text":"Yes"},{"text":"No"}]],"resize_keyboard":true}"""
        val result = FlowEngine.execute("hello", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "keyboard", "Choices", markup),
            FlowBlock(3, "reply", "Ask", "Choose an option")
        ))
        assertTrue(result.success)
        assertEquals(listOf("Choose an option"), result.replies)
        assertEquals(listOf(markup), result.replyMarkups)
    }

    @Test
    fun keyboardSurvivesSkippedReplyAndAttachesToNextMatchingReply() {
        val markup = """{"inline_keyboard":[[{"text":"Help","callback_data":"help"}]]}"""
        val result = FlowEngine.execute("help", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "keyboard", "Help menu", markup),
            FlowBlock(3, "condition", "Only on buy", "equals:buy"),
            FlowBlock(4, "reply", "Buy response", "Purchase"),
            FlowBlock(5, "else", "Fallback branch", ""),
            FlowBlock(6, "reply", "Help response", "Help menu")
        ))
        assertEquals(listOf("Help menu"), result.replies)
        assertEquals(listOf(markup), result.replyMarkups)
    }

    @Test
    fun keyboardAppendedAfterExistingReplyIsRecoveredAndAttached() {
        val markup = """{"inline_keyboard":[[{"text":"Help","callback_data":"help"}]]}"""
        val result = FlowEngine.execute("hello", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "reply", "Welcome", "Hello"),
            FlowBlock(3, "keyboard", "Glass menu", markup)
        ))
        assertTrue(result.success)
        assertEquals(listOf("Hello"), result.replies)
        assertEquals(listOf(markup), result.replyMarkups)
    }

    @Test
    fun keyboardWithoutFollowingReplyIsRejectedWithActionableMessage() {
        val errors = FlowEngine.validate(listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "reply", "Welcome", "Hello"),
            FlowBlock(3, "keyboard", "Glass menu",
                """{"inline_keyboard":[[{"text":"Help","callback_data":"help"}]]}""")
        ))
        assertTrue(errors.any { it.contains("no following Reply block") })
    }

    @Test
    fun inlineKeyboardCallbackDataRoutesToMatchingWorkflowReply() {
        val blocks = listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "condition", "Help callback", "message:equals:menu:help"),
            FlowBlock(3, "reply", "Help response", "Here is the help menu")
        )

        val result = FlowEngine.execute("menu:help", "alex", blocks)

        assertTrue(result.success)
        assertEquals(listOf("Here is the help menu"), result.replies)
    }

    @Test
    fun inlineKeyboardMarkupIsValidatedAndAttached() {
        val markup = """{"inline_keyboard":[[{"text":"Buy","callback_data":"buy"},{"text":"Help","callback_data":"help"}]]}"""
        val result = FlowEngine.execute("hello", "alex", listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "keyboard", "Inline choices", markup),
            FlowBlock(3, "reply", "Menu", "Select")
        ))
        assertTrue(result.success)
        assertEquals(listOf(markup), result.replyMarkups)
        val invalid = FlowEngine.validate(listOf(
            FlowBlock(1, "trigger", "Incoming", ""),
            FlowBlock(2, "keyboard", "Bad keyboard", """{"inline_keyboard":[[{"text":"Missing action"}]]}"""),
            FlowBlock(3, "reply", "Menu", "Select")
        ))
        assertTrue(invalid.any { it.contains("Inline buttons need text") })
    }
}
