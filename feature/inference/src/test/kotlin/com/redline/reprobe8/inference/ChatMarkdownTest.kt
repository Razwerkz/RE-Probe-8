package com.redline.reprobe8.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownTest {

    @Test
    fun `blank markdown produces no blocks`() {
        assertTrue(parseChatMarkdown("").isEmpty())
        assertTrue(parseChatMarkdown("   \n\n").isEmpty())
    }

    @Test
    fun `parses headings and paragraphs`() {
        val blocks = parseChatMarkdown(
            "# Title\n\nFirst line\nsecond line\n\n## Section",
        )

        assertEquals(
            listOf(
                MarkdownBlock.Heading(level = 1, text = "Title"),
                MarkdownBlock.Paragraph("First line\nsecond line"),
                MarkdownBlock.Heading(level = 2, text = "Section"),
            ),
            blocks,
        )
    }

    @Test
    fun `parses bullet and numbered lists`() {
        val blocks = parseChatMarkdown(
            """
            - one
            - two
            * three

            1. first
            2. second
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                MarkdownBlock.BulletList(listOf("one", "two", "three")),
                MarkdownBlock.NumberedList(listOf("first", "second")),
            ),
            blocks,
        )
    }

    @Test
    fun `parses fenced code blocks with language and preserves code text`() {
        val blocks = parseChatMarkdown(
            "Before\n\n```kotlin\nval x = 1\nprintln(x)\n```\n\nAfter",
        )

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph("Before"),
                MarkdownBlock.CodeBlock(language = "kotlin", code = "val x = 1\nprintln(x)"),
                MarkdownBlock.Paragraph("After"),
            ),
            blocks,
        )
    }

    @Test
    fun `unclosed code fence falls back to readable code block`() {
        val blocks = parseChatMarkdown(
            "```json\n{\"a\":1}\nstill code",
        )

        assertEquals(
            listOf(
                MarkdownBlock.CodeBlock(language = "json", code = "{\"a\":1}\nstill code"),
            ),
            blocks,
        )
    }

    @Test
    fun `closing fence must be bare and at least as long as the opening fence`() {
        val trailingInfo = parseChatMarkdown(
            "```kotlin\nval a = 1\n``` trailing\nval b = 2\n```",
        )
        assertEquals(
            listOf(
                MarkdownBlock.CodeBlock(
                    language = "kotlin",
                    code = "val a = 1\n``` trailing\nval b = 2",
                ),
            ),
            trailingInfo,
        )

        val longerFence = parseChatMarkdown("````md\n```\ninner\n````")
        assertEquals(
            listOf(MarkdownBlock.CodeBlock(language = "md", code = "```\ninner")),
            longerFence,
        )

        val tildeFence = parseChatMarkdown("~~~sh\necho hi\n```\n~~~")
        assertEquals(
            listOf(MarkdownBlock.CodeBlock(language = "sh", code = "echo hi\n```")),
            tildeFence,
        )
    }

    @Test
    fun `inline code splits text and code and leaves unmatched backticks untouched`() {
        assertEquals(
            listOf(
                MarkdownInline.Text("run "),
                MarkdownInline.Code("adb shell"),
                MarkdownInline.Text(" now"),
            ),
            parseMarkdownInline("run `adb shell` now"),
        )
        assertEquals(
            listOf(MarkdownInline.Text("open `code")),
            parseMarkdownInline("open `code"),
        )
        assertEquals(
            listOf(MarkdownInline.Text("plain text")),
            parseMarkdownInline("plain text"),
        )
    }
}
