package com.redline.reprobe8.inference

/**
 * Small pure Markdown subset parser for assistant messages. It intentionally
 * supports only fenced code blocks, headings, bullet/numbered lists, inline
 * code and paragraphs so malformed Markdown always renders as readable text.
 */
sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class BulletList(val items: List<String>) : MarkdownBlock
    data class NumberedList(val items: List<String>) : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
}

sealed interface MarkdownInline {
    data class Text(val text: String) : MarkdownInline
    data class Code(val text: String) : MarkdownInline
}

fun parseChatMarkdown(markdown: String): List<MarkdownBlock> {
    if (markdown.isBlank()) return emptyList()
    val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0
    val paragraph = mutableListOf<String>()

    fun flushParagraph() {
        if (paragraph.isNotEmpty()) {
            blocks += MarkdownBlock.Paragraph(paragraph.joinToString("\n"))
            paragraph.clear()
        }
    }

    while (index < lines.size) {
        val line = lines[index]
        val fence = parseOpeningFence(line)
        if (fence != null) {
            flushParagraph()
            val language = fence.info.takeIf { it.isNotEmpty() }
            val codeLines = mutableListOf<String>()
            index++
            while (index < lines.size) {
                val candidate = lines[index]
                if (isClosingFence(candidate, fence)) {
                    index++
                    break
                }
                codeLines += candidate
                index++
            }
            blocks += MarkdownBlock.CodeBlock(language = language, code = codeLines.joinToString("\n"))
            continue
        }
        if (line.isBlank()) {
            flushParagraph()
            index++
            continue
        }
        val heading = parseHeading(line)
        if (heading != null) {
            flushParagraph()
            blocks += heading
            index++
            continue
        }
        if (isBulletLine(line)) {
            flushParagraph()
            val items = mutableListOf<String>()
            while (index < lines.size && isBulletLine(lines[index])) {
                items += lines[index].trimStart().drop(2).trim()
                index++
            }
            blocks += MarkdownBlock.BulletList(items)
            continue
        }
        if (isNumberedLine(line)) {
            flushParagraph()
            val items = mutableListOf<String>()
            while (index < lines.size && isNumberedLine(lines[index])) {
                val trimmed = lines[index].trimStart()
                val separator = trimmed.indexOfFirst { it == '.' || it == ')' }
                items += trimmed.drop(separator + 1).trim()
                index++
            }
            blocks += MarkdownBlock.NumberedList(items)
            continue
        }
        paragraph += line
        index++
    }
    flushParagraph()
    return blocks
}

fun parseMarkdownInline(text: String): List<MarkdownInline> {
    if (text.isEmpty()) return emptyList()
    val segments = mutableListOf<MarkdownInline>()
    val plain = StringBuilder()
    var index = 0
    while (index < text.length) {
        if (text[index] == '`') {
            val close = text.indexOf('`', startIndex = index + 1)
            if (close > index + 1) {
                if (plain.isNotEmpty()) {
                    segments += MarkdownInline.Text(plain.toString())
                    plain.clear()
                }
                segments += MarkdownInline.Code(text.substring(index + 1, close))
                index = close + 1
                continue
            }
        }
        plain.append(text[index])
        index++
    }
    if (plain.isNotEmpty()) segments += MarkdownInline.Text(plain.toString())
    return segments
}

private data class Fence(
    val char: Char,
    val length: Int,
    val info: String,
)

private fun parseOpeningFence(line: String): Fence? {
    val trimmed = line.trimStart()
    val char = when {
        trimmed.startsWith("```") -> '`'
        trimmed.startsWith("~~~") -> '~'
        else -> return null
    }
    val length = trimmed.takeWhile { it == char }.length
    if (length < 3) return null
    val info = trimmed.drop(length).trim()
    if (char == '`' && info.contains('`')) return null
    return Fence(char = char, length = length, info = info)
}

private fun isClosingFence(line: String, opening: Fence): Boolean {
    val trimmed = line.trimStart()
    val length = trimmed.takeWhile { it == opening.char }.length
    if (length < opening.length) return false
    return trimmed.drop(length).isBlank()
}

private fun parseHeading(line: String): MarkdownBlock.Heading? {
    val trimmed = line.trimStart()
    val hashes = trimmed.takeWhile { it == '#' }.length
    if (hashes !in 1..6) return null
    if (trimmed.length <= hashes || trimmed[hashes] != ' ') return null
    return MarkdownBlock.Heading(hashes, trimmed.drop(hashes + 1).trim())
}

private fun isBulletLine(line: String): Boolean {
    val trimmed = line.trimStart()
    if (trimmed.length < 2) return false
    return (trimmed[0] == '-' || trimmed[0] == '*' || trimmed[0] == '+') && trimmed[1] == ' '
}

private fun isNumberedLine(line: String): Boolean {
    val trimmed = line.trimStart()
    val digits = trimmed.takeWhile { it.isDigit() }
    if (digits.isEmpty() || digits.length > 3) return false
    val next = trimmed.getOrNull(digits.length) ?: return false
    val after = trimmed.getOrNull(digits.length + 1)
    return (next == '.' || next == ')') && after == ' '
}
