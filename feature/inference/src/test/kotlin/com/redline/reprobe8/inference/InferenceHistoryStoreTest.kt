package com.redline.reprobe8.inference

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InferenceHistoryStoreTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun store(
        maxBytes: Int = MAX_HISTORY_FILE_BYTES,
        maxSessions: Int = MAX_STORED_SESSIONS,
    ): InferenceHistoryStore {
        return InferenceHistoryStore(
            file = File(tempFolder.root, "inference_history.json"),
            maxBytes = maxBytes,
            maxSessions = maxSessions,
        )
    }

    @Test
    fun `save and load round trip sessions messages metadata and timestamps`() {
        val store = store()
        val session = StoredInferenceSession(
            id = "s1",
            title = "Audit",
            createdAt = 100L,
            updatedAt = 200L,
            selectedModelId = "gemma-4-E4B-it-Q4_0",
            providerId = "local-server",
            providerLabel = "Local server (llama.cpp)",
            systemPromptPresetId = "report",
            customSystemPrompt = "custom instruction",
            showReasoningByDefault = false,
            pinnedMessageIds = listOf(1L),
            excludedMessageIds = listOf(2L),
            reasoningExpandedById = mapOf("3" to true),
            sourceLabel = "Network probe",
            messages = listOf(
                StoredChatMessage(
                    id = 1L,
                    role = "USER",
                    content = "Hello",
                    sourceLabel = "Network probe",
                    attachmentName = "notes.txt",
                ),
                StoredChatMessage(
                    id = 3L,
                    role = "ASSISTANT",
                    content = "Answer",
                    reasoning = "Think",
                    truncated = true,
                    suggestedMaxTokens = 1024,
                    providerLabel = "Local server (llama.cpp)",
                    actualModelId = "Qwen3.5-4B-IQ4_NL",
                    fallbackUsed = true,
                    statsElapsedMs = 2_000L,
                    statsOutputTokens = 10,
                    statsTokensPerSecond = 5.0,
                ),
            ),
        )

        val saved = store.save(listOf(session))

        assertEquals(listOf(session), saved)
        val loaded = store.load()
        assertNull(loaded.issue)
        assertEquals(listOf(session), loaded.sessions)
        val summary = loaded.sessions.single().summary()
        assertEquals("s1", summary.id)
        assertEquals("Audit", summary.title)
        assertEquals(2, summary.messageCount)
        assertTrue(summary.preview.contains("Answer"))
        assertEquals("Local server (llama.cpp)", summary.providerLabel)
        assertEquals("gemma-4-E4B-it-Q4_0", summary.selectedModelId)
    }

    @Test
    fun `chat ui messages convert to stored form and back preserving fields`() {
        val message = ChatUiMessage(
            id = 7L,
            role = ChatRole.ASSISTANT,
            content = "Answer",
            reasoning = "Reasoning",
            truncated = true,
            suggestedMaxTokens = 512,
            stopped = true,
            error = "boom",
            providerLabel = "Provider",
            actualModelId = "model",
            fallbackUsed = true,
            sourceLabel = "Source",
            attachmentName = "file.txt",
            stats = GenerationStats(1_500L, 12, 8.0),
        )

        assertEquals(message, message.toStored().toUi())
    }

    @Test
    fun `missing corrupted and version mismatched files are handled safely`() {
        val store = store()
        assertTrue(store.load().sessions.isEmpty())
        assertNull(store.load().issue)

        val file = File(tempFolder.root, "inference_history.json")
        file.writeText("{not valid json")
        val corrupted = store.load()
        assertTrue(corrupted.sessions.isEmpty())
        assertEquals(HistoryLoadIssue.CORRUPTED, corrupted.issue)

        file.writeText("""{"version":99,"sessions":[]}""")
        val versionMismatch = store.load()
        assertTrue(versionMismatch.sessions.isEmpty())
        assertEquals(HistoryLoadIssue.VERSION_MISMATCH, versionMismatch.issue)
    }

    @Test
    fun `version mismatch is quarantined before a later save replaces the history`() {
        val store = store()
        val file = File(tempFolder.root, "inference_history.json")
        val original = """{"version":99,"sessions":[{"id":"future","title":"Future","createdAt":1,"updatedAt":2}]}"""
        file.writeText(original)

        val loaded = store.load()

        assertEquals(HistoryLoadIssue.VERSION_MISMATCH, loaded.issue)
        val backup = File(tempFolder.root, "inference_history.json.bak")
        assertTrue(backup.exists())
        assertEquals(original, backup.readText())

        store.save(
            listOf(
                StoredInferenceSession(
                    id = "fresh",
                    title = "Fresh",
                    createdAt = 3L,
                    updatedAt = 4L,
                    messages = listOf(StoredChatMessage(id = 1L, role = "USER", content = "new")),
                ),
            ),
        )

        assertEquals(listOf("fresh"), store.load().sessions.map { it.id })
        assertEquals(original, backup.readText())
    }

    @Test
    fun `save reports failure instead of silently swallowing a write error`() {
        val historyDir = File(tempFolder.root, "unwritable_history").apply { mkdirs() }
        val store = InferenceHistoryStore(historyDir)

        val outcome = runCatching {
            store.save(
                listOf(
                    StoredInferenceSession(
                        id = "s1",
                        title = "S",
                        createdAt = 1L,
                        updatedAt = 2L,
                        messages = listOf(StoredChatMessage(id = 1L, role = "USER", content = "x")),
                    ),
                ),
            )
        }

        assertTrue("save should throw when history cannot be written", outcome.isFailure)
    }

    @Test
    fun `save enforces session cap keeping most recently updated sessions`() {
        val store = store(maxSessions = 3)
        val sessions = (1..5).map { index ->
            StoredInferenceSession(
                id = "s$index",
                title = "T$index",
                createdAt = index.toLong(),
                updatedAt = index.toLong(),
                messages = listOf(StoredChatMessage(id = 1L, role = "USER", content = "m$index")),
            )
        }

        val saved = store.save(sessions)

        assertEquals(listOf("s5", "s4", "s3"), saved.map { it.id })
        assertEquals(saved, store.load().sessions)
    }

    @Test
    fun `save enforces byte cap by trimming stored history`() {
        val store = store(maxBytes = 2_000, maxSessions = 10)
        val big = StoredInferenceSession(
            id = "big",
            title = "Big",
            createdAt = 1L,
            updatedAt = 2L,
            messages = (1..5).map { index ->
                StoredChatMessage(id = index.toLong(), role = "USER", content = "x".repeat(400))
            },
        )

        val saved = store.save(listOf(big))

        assertTrue(saved.isNotEmpty())
        val storedMessages = saved.single().messages
        assertTrue(storedMessages.size < 5 || storedMessages.single().content.length < 400)
        val file = File(tempFolder.root, "inference_history.json")
        assertTrue("file size ${file.length()} should be within cap", file.length() <= 2_000)
        assertNull(store.load().issue)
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
    fun `save trims emoji content without leaving unpaired surrogates`() {
        val store = store(maxBytes = 1_200, maxSessions = 10)
        val emoji = "\uD83D\uDE00"
        val big = StoredInferenceSession(
            id = "emoji",
            title = "Emoji",
            createdAt = 1L,
            updatedAt = 2L,
            messages = listOf(
                StoredChatMessage(
                    id = 1L,
                    role = "ASSISTANT",
                    content = emoji.repeat(400),
                    reasoning = emoji.repeat(400),
                ),
            ),
        )

        val saved = store.save(listOf(big))

        assertTrue(saved.isNotEmpty())
        val message = saved.single().messages.single()
        assertFalse(hasUnpairedSurrogate(message.reasoning))
        assertFalse(hasUnpairedSurrogate(message.content))
    }

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                char.isHighSurrogate() -> {
                    if (index + 1 >= text.length || !text[index + 1].isLowSurrogate()) return true
                    index += 2
                }

                char.isLowSurrogate() -> return true
                else -> index += 1
            }
        }
        return false
    }

    @Test
    fun `save trims reasoning before truncating content under byte cap`() {
        val store = store(maxBytes = 2_000, maxSessions = 10)
        val big = StoredInferenceSession(
            id = "big",
            title = "Big",
            createdAt = 1L,
            updatedAt = 2L,
            messages = listOf(
                StoredChatMessage(
                    id = 1L,
                    role = "ASSISTANT",
                    content = "Final answer",
                    reasoning = "r".repeat(5_000),
                ),
            ),
        )

        val saved = store.save(listOf(big))

        assertTrue(saved.isNotEmpty())
        val message = saved.single().messages.single()
        assertTrue("long reasoning should be trimmed first", message.reasoning.length < 5_000)
        assertEquals("Final answer", message.content)
        val file = File(tempFolder.root, "inference_history.json")
        assertTrue("file size ${file.length()} should be within cap", file.length() <= 2_000)
        assertNull(store.load().issue)
    }

    @Test
    fun `auto session title uses first user line and falls back sensibly`() {
        val titled = autoSessionTitle(
            listOf(ChatUiMessage(id = 1L, role = ChatRole.USER, content = "First user line\nsecond line")),
        )
        assertEquals("First user line", titled)

        val longTitle = autoSessionTitle(
            listOf(ChatUiMessage(id = 1L, role = ChatRole.USER, content = "a".repeat(80))),
        )
        assertTrue(longTitle.length <= 48)
        assertEquals("Untitled session", autoSessionTitle(emptyList()))
        assertEquals(
            "Untitled session",
            autoSessionTitle(listOf(ChatUiMessage(id = 1L, role = ChatRole.ASSISTANT, content = "hi"))),
        )
        assertFalse(titled.isBlank())
    }
}
