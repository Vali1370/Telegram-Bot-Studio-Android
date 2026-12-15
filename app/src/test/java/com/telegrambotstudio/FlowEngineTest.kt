package com.telegrambotstudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowEngineTest {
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
}
