package com.redline.reprobe8.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTrimmerTest {

    @Test
    fun `estimateTokens includes serialized tool calls`() {
        val plain = ChatMessage.assistant("")
        val withTool = ChatMessage.assistantToolCalls(
            listOf(
                LlmToolCall(
                    id = "call_1",
                    function = LlmFunctionCall(
                        name = "net.port_inventory",
                        arguments = """{"host":"127.0.0.1","ports":[80,443,8080,8443]}""",
                    ),
                ),
            ),
        )

        val toolTokens = ContextTrimmer.estimateTokens(listOf(withTool))
        val plainTokens = ContextTrimmer.estimateTokens(listOf(plain))
        assertTrue("tool call tokens ($toolTokens) should exceed plain tokens ($plainTokens)", toolTokens > plainTokens + 10)
    }

    @Test
    fun `trim keeps assistant tool calls and tool results atomic when dropping old turns`() {
        val system = ChatMessage.system("sys")
        val toolCalls = ChatMessage.assistantToolCalls(
            listOf(LlmToolCall("c1", function = LlmFunctionCall("net.probe", "{}"))),
        )
        val toolReply = ChatMessage.tool("c1", "ok")
        val history = listOf(
            system,
            ChatMessage.user("u0:" + "a".repeat(4000)),
            toolCalls,
            toolReply,
            ChatMessage.user("u1:" + "a".repeat(4000)),
            ChatMessage.assistant("a1"),
        )

        val trimmed = ContextTrimmer.trim(history, "gemma-4-E4B-it-Q4_0", budgetTokens = 1100)

        assertEquals(system, trimmed.first())
        assertTrue("old tool turn should be dropped", trimmed.none { it.role == ChatMessage.ROLE_TOOL })
        assertTrue(trimmed.none { it.toolCalls.isNotEmpty() })
        assertTrue(trimmed[1].content.startsWith("u1:"))
    }

    @Test
    fun `trim keeps tool call group together when it fits`() {
        val system = ChatMessage.system("sys")
        val toolCalls = ChatMessage.assistantToolCalls(
            listOf(LlmToolCall("c1", function = LlmFunctionCall("net.probe", "{}"))),
        )
        val toolReply = ChatMessage.tool("c1", "ok")
        val history = listOf(
            system,
            ChatMessage.user("run probe"),
            toolCalls,
            toolReply,
            ChatMessage.assistant("done"),
        )

        val trimmed = ContextTrimmer.trim(history, "gemma-4-E4B-it-Q4_0", budgetTokens = 4000)

        assertEquals(history, trimmed)
    }

    @Test
    fun `trim never leaves an orphaned tool message at conversation start`() {
        val toolCalls = ChatMessage.assistantToolCalls(
            listOf(LlmToolCall("c1", function = LlmFunctionCall("probe", "{}"))),
        )
        val toolReply = ChatMessage.tool("c1", "result")
        val history = listOf(
            ChatMessage.system("sys"),
            toolCalls,
            toolReply,
            ChatMessage.user("u:" + "a".repeat(4000)),
            ChatMessage.assistant("a:" + "b".repeat(4000)),
        )

        val trimmed = ContextTrimmer.trim(history, "gemma-4-E4B-it-Q4_0", budgetTokens = 2600)

        val firstNonSystem = trimmed.firstOrNull { it.role != ChatMessage.ROLE_SYSTEM }
        assertFalse(firstNonSystem?.role == ChatMessage.ROLE_TOOL)
        if (trimmed.any { it.role == ChatMessage.ROLE_TOOL }) {
            assertTrue(trimmed.any { it.toolCalls.isNotEmpty() })
        }
    }

    @Test
    fun `pinned conversation survives trimming in original order`() {
        val system = ChatMessage.system("sys")
        val history = listOf(system) + (0 until 8).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(4000)),
                ChatMessage.assistant("a$i:" + "b".repeat(4000)),
            )
        }
        val pinnedIndex = 1 // u0

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            pinnedIndices = setOf(pinnedIndex),
        )

        assertTrue(plan.messages.any { it.content.startsWith("u0:") })
        assertTrue(pinnedIndex in plan.includedIndices)
        assertEquals(system, plan.messages.first())
        assertEquals(plan.messages, ContextTrimmer.trim(history, "gemma-4-E4B-it-Q4_0", pinnedIndices = setOf(pinnedIndex)))
        assertTrue(plan.includedIndices.size < history.size)
        assertEquals(history.indices.toSet() - plan.includedIndices, plan.trimmedIndices)
        val indicesOfIncluded = plan.messages.map { msg -> history.indexOfFirst { it === msg || it == msg } }
        assertEquals(indicesOfIncluded.sorted(), indicesOfIncluded)
    }

    @Test
    fun `pinning a tool call group keeps both call and tool result`() {
        val system = ChatMessage.system("sys")
        val toolCalls = ChatMessage.assistantToolCalls(
            listOf(LlmToolCall("c1", function = LlmFunctionCall("probe", "{}"))),
        )
        val toolReply = ChatMessage.tool("c1", "ok")
        val history = listOf(
            system,
            ChatMessage.user("u0:" + "a".repeat(4000)),
            toolCalls,
            toolReply,
        ) + (1 until 6).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(4000)),
                ChatMessage.assistant("a$i:" + "b".repeat(4000)),
            )
        }

        val pinnedCallIndex = 2 // assistant toolCalls
        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            pinnedIndices = setOf(pinnedCallIndex),
        )

        assertTrue(plan.messages.any { it.toolCalls.isNotEmpty() })
        assertTrue(plan.messages.any { it.role == ChatMessage.ROLE_TOOL && it.toolCallId == "c1" })
        assertTrue(pinnedCallIndex in plan.includedIndices)
        assertTrue(3 in plan.includedIndices)
        val firstNonSystem = plan.messages.firstOrNull { it.role != ChatMessage.ROLE_SYSTEM }
        assertFalse(firstNonSystem?.role == ChatMessage.ROLE_TOOL)
    }

    @Test
    fun `trimWithPlan reports included and trimmed indices matching messages`() {
        val system = ChatMessage.system("sys")
        val history = listOf(system) + (0 until 6).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(2000)),
                ChatMessage.assistant("a$i:" + "b".repeat(2000)),
            )
        }

        val plan = ContextTrimmer.trimWithPlan(history, "gemma-4-E4B-it-Q4_0", budgetTokens = 2500)

        assertTrue(plan.includedIndices.isNotEmpty())
        assertTrue(plan.trimmedIndices.isNotEmpty())
        assertEquals(history.indices.toSet(), plan.includedIndices + plan.trimmedIndices)
        assertTrue(plan.includedIndices.intersect(plan.trimmedIndices).isEmpty())
        assertEquals(plan.includedIndices.size, plan.messages.size)
        assertEquals(system, plan.messages.first())
        assertEquals(history.last(), plan.messages.last())
    }
}
