package com.redline.reprobe8.inference

import com.redline.reprobe8.llm.ChatMessage
import com.redline.reprobe8.llm.LlmModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceContextControlsTest {

    @Test
    fun `parseTextAttachment accepts UTF-8 text JSON and markdown`() {
        val result = parseTextAttachment("probe.json", """{"host":"127.0.0.1"}""".toByteArray())
        assertTrue(result is AttachmentParseResult.Success)
        val attachment = (result as AttachmentParseResult.Success).attachment
        assertEquals("probe.json", attachment.name)
        assertEquals("""{"host":"127.0.0.1"}""", attachment.text)
        assertTrue(attachment.byteSize > 0)

        val markdown = parseTextAttachment("notes.md", "# Heading\n- item\n".toByteArray())
        assertTrue(markdown is AttachmentParseResult.Success)

        val unnamed = parseTextAttachment("   ", "hello".toByteArray())
        assertEquals("attachment.txt", (unnamed as AttachmentParseResult.Success).attachment.name)
    }

    @Test
    fun `parseTextAttachment sanitizes attachment names and caps length`() {
        val result = parseTextAttachment("  bad\nname\tfile.txt  ", "hello".toByteArray())
        val attachment = (result as AttachmentParseResult.Success).attachment
        assertEquals("bad name file.txt", attachment.name)
        assertFalse(attachment.name.any { it.isISOControl() })

        val longName = parseTextAttachment("a".repeat(300), "hello".toByteArray())
        val shortened = (longName as AttachmentParseResult.Success).attachment.name
        assertTrue(shortened.length <= 120)
    }

    @Test
    fun `parseTextAttachment rejects oversized files with a readable message`() {
        val bytes = ByteArray(MAX_ATTACHMENT_BYTES + 1) { 'a'.code.toByte() }

        val result = parseTextAttachment("big.txt", bytes)

        assertTrue(result is AttachmentParseResult.Failure)
        val message = (result as AttachmentParseResult.Failure).message
        assertTrue(message.contains("too large"))
        assertTrue(message.contains("64 KiB"))

        val multiMegabyte = parseTextAttachment("huge.txt", ByteArray(5 * 1024 * 1024))
        assertTrue(multiMegabyte is AttachmentParseResult.Failure)
        val multiMessage = (multiMegabyte as AttachmentParseResult.Failure).message
        assertTrue(multiMessage.contains("5.0 MiB"))
        assertTrue(multiMessage.contains("64 KiB"))
    }

    @Test
    fun `parseTextAttachment rejects binary and invalid UTF-8 data`() {
        val binary = parseTextAttachment("blob.bin", byteArrayOf(0x00, 0x01, 0x02, 0x03))
        assertTrue(binary is AttachmentParseResult.Failure)
        assertTrue((binary as AttachmentParseResult.Failure).message.contains("binary"))

        val invalidUtf8 = parseTextAttachment("bad.txt", byteArrayOf(0xC3.toByte(), 0x28))
        assertTrue(invalidUtf8 is AttachmentParseResult.Failure)
        assertTrue((invalidUtf8 as AttachmentParseResult.Failure).message.contains("UTF-8"))
    }

    @Test
    fun `buildUserMessageContent labels attachment name and keeps prompt text`() {
        val attachment = AttachedText("probe.json", """{"ok":true}""")

        val withInput = buildUserMessageContent("  Analyze this  ", attachment)
        assertEquals(
            "Analyze this\n\nAttached: probe.json\n```\n{\"ok\":true}\n```",
            withInput,
        )
        val attachmentOnly = buildUserMessageContent("   ", attachment)
        assertTrue(attachmentOnly.startsWith("Attached: probe.json"))
        assertEquals("plain prompt", buildUserMessageContent(" plain prompt ", null))
    }

    @Test
    fun `buildUserMessageContent sanitizes names and extends fence around backticks`() {
        val attachment = AttachedText("notes.md", "before\n```\ninside\n```\nafter")

        val content = buildUserMessageContent("Inspect", attachment)

        assertEquals(
            "Inspect\n\nAttached: notes.md\n````\nbefore\n```\ninside\n```\nafter\n````",
            content,
        )

        val unsafeName = buildUserMessageContent("Check", AttachedText("evil\nAttached: file.txt", "ok"))
        assertEquals("Check\n\nAttached: evil Attached: file.txt\n```\nok\n```", unsafeName)
    }

    @Test
    fun `prepareRequestHistory skips excluded empty and error messages and maps pins`() {
        val messages = listOf(
            ChatUiMessage(id = 1, role = ChatRole.USER, content = "hello"),
            ChatUiMessage(id = 2, role = ChatRole.ASSISTANT, content = "", error = "failed"),
            ChatUiMessage(id = 3, role = ChatRole.ASSISTANT, content = "answer"),
            ChatUiMessage(id = 4, role = ChatRole.USER, content = "excluded"),
            ChatUiMessage(id = 5, role = ChatRole.USER, content = "active placeholder"),
        )

        val prepared = prepareRequestHistory(
            uiMessages = messages,
            systemPrompt = "sys",
            pinnedMessageIds = setOf(1),
            excludedMessageIds = setOf(4),
            excludeAssistantId = 5,
        )

        assertEquals(
            listOf(ChatMessage.ROLE_SYSTEM, ChatMessage.ROLE_USER, ChatMessage.ROLE_ASSISTANT),
            prepared.messages.map { it.role },
        )
        assertEquals(listOf("sys", "hello", "answer"), prepared.messages.map { it.content })
        assertEquals(setOf(1), prepared.pinnedIndices)
        assertEquals(1L, prepared.messageIdByHistoryIndex[1])
        assertEquals(3L, prepared.messageIdByHistoryIndex[2])
    }

    @Test
    fun `buildContextPlan marks included trimmed excluded and pinned messages`() {
        val model = LlmModel(id = "gemma-4-E4B-it-Q4_0", contextLimit = 8192)
        val messages = buildList {
            add(ChatUiMessage(id = 1, role = ChatRole.USER, content = "first pinned"))
            add(ChatUiMessage(id = 2, role = ChatRole.ASSISTANT, content = "pinned answer"))
            add(ChatUiMessage(id = 3, role = ChatRole.USER, content = "middle " + "b".repeat(32_000)))
            add(ChatUiMessage(id = 4, role = ChatRole.ASSISTANT, content = "old huge answer"))
            add(ChatUiMessage(id = 5, role = ChatRole.USER, content = "second"))
            add(ChatUiMessage(id = 6, role = ChatRole.ASSISTANT, content = "latest answer"))
            add(ChatUiMessage(id = 7, role = ChatRole.USER, content = "excluded message"))
        }

        val plan = buildContextPlan(
            uiMessages = messages,
            systemPrompt = "sys",
            model = model,
            pinnedMessageIds = setOf(1),
            excludedMessageIds = setOf(7),
        )

        val byId = plan.entries.associateBy { it.messageId }
        assertEquals(7, plan.entries.size)
        assertTrue(byId.getValue(1).included)
        assertTrue(byId.getValue(1).pinned)
        assertTrue(byId.getValue(2).included)
        assertTrue(byId.getValue(6).included)
        assertFalse(byId.getValue(3).included)
        assertFalse(byId.getValue(4).included)
        assertTrue(byId.getValue(7).excluded)
        assertFalse(byId.getValue(7).included)
        assertTrue(plan.includedTokens > 0)
        assertEquals(8192, plan.contextLimitTokens)
        assertTrue(plan.budgetTokens < 8192)
    }

    @Test
    fun `searchConversation matches content and reasoning case insensitively`() {
        val messages = listOf(
            ChatUiMessage(id = 1, role = ChatRole.USER, content = "Check TLS handshake"),
            ChatUiMessage(id = 2, role = ChatRole.ASSISTANT, content = "No issue", reasoning = "tls certificate verified"),
            ChatUiMessage(id = 3, role = ChatRole.ASSISTANT, content = "Done"),
        )

        val contentMatches = searchConversation(messages, "tls")
        assertEquals(listOf(1L, 2L), contentMatches.map { it.messageId })
        assertTrue(contentMatches.all { it.snippet.contains("tls", ignoreCase = true) })

        assertTrue(searchConversation(messages, "   ").isEmpty())
        assertTrue(searchConversation(messages, "missing").isEmpty())
    }

    @Test
    fun `nextSearchMatchPosition wraps in both directions`() {
        assertEquals(0, nextSearchMatchPosition(-1, 3, forward = true))
        assertEquals(1, nextSearchMatchPosition(0, 3, forward = true))
        assertEquals(0, nextSearchMatchPosition(2, 3, forward = true))
        assertEquals(2, nextSearchMatchPosition(-1, 3, forward = false))
        assertEquals(2, nextSearchMatchPosition(0, 3, forward = false))
        assertEquals(-1, nextSearchMatchPosition(0, 0, forward = true))
    }

    @Test
    fun `clampSearchMatchPosition keeps position inside a shrinking match list`() {
        assertEquals(-1, clampSearchMatchPosition(1, 0))
        assertEquals(-1, clampSearchMatchPosition(-1, 3))
        assertEquals(0, clampSearchMatchPosition(1, 1))
        assertEquals(1, clampSearchMatchPosition(1, 3))
        assertEquals(2, clampSearchMatchPosition(5, 3))
    }
}
