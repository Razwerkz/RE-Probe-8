package com.redline.reprobe8.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun `oversized multi-message turn group keeps user turn and drops oldest tool subgroup`() {
        val system = ChatMessage.system("sys")
        val callOld = ChatMessage.assistantToolCalls(
            listOf(LlmToolCall("c1", function = LlmFunctionCall("probe", "{}"))),
        )
        val toolOld = ChatMessage.tool("c1", "old:" + "o".repeat(3996))
        val callNew = ChatMessage.assistantToolCalls(
            listOf(LlmToolCall("c2", function = LlmFunctionCall("probe", "{}"))),
        )
        val toolNew = ChatMessage.tool("c2", "new:" + "n".repeat(396))
        val history = listOf(
            system,
            ChatMessage.user("u:" + "a".repeat(1998)),
            callOld,
            toolOld,
            callNew,
            toolNew,
            ChatMessage.assistant("final"),
        )
        val budget = 800

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            budgetTokens = budget,
        )

        assertEquals(system, plan.messages.first())
        val firstNonSystem = plan.messages.firstOrNull { it.role != ChatMessage.ROLE_SYSTEM }
        assertEquals(ChatMessage.ROLE_USER, firstNonSystem?.role)
        assertTrue(firstNonSystem!!.content.startsWith("u:"))
        assertTrue("oldest tool subgroup should be dropped", plan.trimmedIndices.containsAll(listOf(2, 3)))
        assertTrue("newer tool subgroup should remain", 4 in plan.includedIndices && 5 in plan.includedIndices)
        assertTrue(plan.messages.none { it.toolCallId == "c1" })
        assertTrue(plan.messages.any { it.toolCallId == "c2" })
        assertTrue(ContextTrimmer.estimateTokens(plan.messages) <= budget)
        assertEquals(history.indices.toSet(), plan.includedIndices + plan.trimmedIndices)
        assertTrue(plan.includedIndices.intersect(plan.trimmedIndices).isEmpty())
    }

    @Test
    fun `oversized multi-message group truncates content while keeping the user turn`() {
        val system = ChatMessage.system("sys")
        val history = listOf(
            system,
            ChatMessage.user("ask:" + "q".repeat(3996)),
            ChatMessage.assistant("ans:" + "r".repeat(3996)),
        )
        val budget = 1000

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            budgetTokens = budget,
        )

        assertEquals(system, plan.messages.first())
        val firstNonSystem = plan.messages.firstOrNull { it.role != ChatMessage.ROLE_SYSTEM }
        assertEquals(ChatMessage.ROLE_USER, firstNonSystem?.role)
        assertTrue(firstNonSystem!!.content.startsWith("ask:"))
        assertTrue(ContextTrimmer.estimateTokens(plan.messages) <= budget)
    }

    @Test
    fun `pinned older group survives an oversized newest group within budget`() {
        val system = ChatMessage.system("sys")
        val pinnedUser = ChatMessage.user("pinned:" + "p".repeat(1000))
        val newestUser = ChatMessage.user("newest:" + "n".repeat(8000))
        val history = listOf(
            system,
            pinnedUser,
            ChatMessage.assistant("pinned answer"),
            newestUser,
            ChatMessage.assistant("newest answer"),
        )
        val budget = 800

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            budgetTokens = budget,
            pinnedIndices = setOf(1),
        )

        assertTrue(
            "pinned older turn must survive",
            plan.messages.any { it.role == ChatMessage.ROLE_USER && it.content.startsWith("pinned:") },
        )
        assertTrue(1 in plan.includedIndices)
        assertTrue(
            "newest turn should also be preserved when truncation fits",
            plan.messages.any { it.role == ChatMessage.ROLE_USER && it.content.startsWith("newest:") },
        )
        assertTrue(ContextTrimmer.estimateTokens(plan.messages) <= budget)
        assertEquals(system, plan.messages.first())
        assertEquals(history.indices.toSet(), plan.includedIndices + plan.trimmedIndices)
        assertTrue(plan.includedIndices.intersect(plan.trimmedIndices).isEmpty())
    }

    @Test
    fun `oversized pinned older turn cannot crowd out short newest user turn`() {
        val system = ChatMessage.system("sys")
        val pinnedUser = ChatMessage.user("pinned:" + "p".repeat(8000))
        val history = listOf(
            system,
            pinnedUser,
            ChatMessage.assistant("pinned answer"),
            ChatMessage.user("latest:check this"),
        )
        val budget = 600

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            budgetTokens = budget,
            pinnedIndices = setOf(1),
        )

        val newest = plan.messages.lastOrNull {
            it.role == ChatMessage.ROLE_USER && it.content.startsWith("latest:")
        }
        assertNotNull("newest user turn must survive", newest)
        assertEquals("latest:check this", newest?.content)
        assertTrue(
            "pinned older turn should still be represented",
            plan.messages.any { it.role == ChatMessage.ROLE_USER && it.content.startsWith("pinned:") },
        )
        assertTrue(ContextTrimmer.estimateTokens(plan.messages) <= budget)
        assertTrue(
            "empty truncated assistant content should not be kept",
            plan.messages.none {
                it.role == ChatMessage.ROLE_ASSISTANT &&
                    it.content.isEmpty() &&
                    it.toolCalls.isEmpty()
            },
        )
    }

    @Test
    fun `active newest turn fits fully before oversized pinned turn gets remaining budget`() {
        val system = ChatMessage.system("sys")
        val pinned = ChatMessage.user("p:" + "p".repeat(4000))
        val active = ChatMessage.user("n".repeat(224))
        val history = listOf(system, pinned, active)
        val budget = 105

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            budgetTokens = budget,
            pinnedIndices = setOf(1),
        )

        assertEquals(active, plan.messages.lastOrNull())
        assertTrue(
            "pinned older turn should still be represented",
            plan.messages.any { it.role == ChatMessage.ROLE_USER && it.content.startsWith("p:") },
        )
        assertTrue(ContextTrimmer.estimateTokens(plan.messages) <= budget)
    }

    @Test
    fun `surrogate safe truncation never splits a utf16 pair`() {
        val emoji = "\uD83D\uDE00"
        val text = "a$emoji$emoji"

        assertEquals(text, truncatePreservingSurrogates(text, text.length))
        assertEquals("", truncatePreservingSurrogates(text, 0))
        assertEquals("a", truncatePreservingSurrogates(text, 2))
        assertEquals("a$emoji", truncatePreservingSurrogates(text, 3))
        assertFalse(truncatePreservingSurrogates(text, 2).lastOrNull()?.isHighSurrogate() ?: false)
    }

    @Test
    fun `pinned groups are capped to the token budget`() {
        val system = ChatMessage.system("sys")
        val history = listOf(system) + (0 until 3).flatMap { i ->
            listOf(
                ChatMessage.user("u$i:" + "a".repeat(4000)),
                ChatMessage.assistant("a$i"),
            )
        }
        val pinned = setOf(1, 3, 5)
        val budget = 2000

        val plan = ContextTrimmer.trimWithPlan(
            history,
            "gemma-4-E4B-it-Q4_0",
            budgetTokens = budget,
            pinnedIndices = pinned,
        )

        assertTrue(ContextTrimmer.estimateTokens(plan.messages) <= budget)
        assertTrue(plan.messages.any { it.role == ChatMessage.ROLE_USER })
        assertTrue(plan.includedIndices.intersect(pinned).isNotEmpty())
        assertEquals(history.indices.toSet(), plan.includedIndices + plan.trimmedIndices)
        assertTrue(plan.includedIndices.intersect(plan.trimmedIndices).isEmpty())
        assertEquals(plan.includedIndices.size, plan.messages.size)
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
