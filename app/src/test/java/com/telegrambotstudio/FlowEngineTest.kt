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
        assertTrue(result.trace.any { it.contains("not matched") })
    }

    @Test
    fun workflowWithoutTriggerIsRejected() {
        val result = FlowEngine.execute("Hello", "alex", listOf(FlowBlock(1, "reply", "Reply", "Hi")))

        assertFalse(result.success)
        assertNull(result.reply)
    }
}
