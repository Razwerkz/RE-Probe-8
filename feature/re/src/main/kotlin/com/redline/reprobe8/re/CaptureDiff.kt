package com.redline.reprobe8.re

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

data class CaptureDiffInput(
    val label: String,
    val bytes: ByteArray,
    val textHint: Boolean = false,
)

enum class DiffKind { EQUAL, CHANGED, LEFT_ONLY, RIGHT_ONLY }

data class TextDiffRow(
    val leftLineNumber: Int?,
    val leftText: String?,
    val rightLineNumber: Int?,
    val rightText: String?,
    val kind: DiffKind,
)

data class TextDiff(
    val rows: List<TextDiffRow>,
    val addedLines: Int,
    val removedLines: Int,
    val truncated: Boolean,
)

data class ByteDiffRow(
    val offset: Int,
    val leftHex: String?,
    val rightHex: String?,
    val leftAscii: String?,
    val rightAscii: String?,
    val kind: DiffKind,
)

data class ByteDiff(
    val leftSize: Int,
    val rightSize: Int,
    val totalDifferingOffsets: Int,
    val rows: List<ByteDiffRow>,
    val truncated: Boolean,
)

sealed interface CaptureDiffResult {
    data class Text(val diff: TextDiff) : CaptureDiffResult
    data class Bytes(val diff: ByteDiff) : CaptureDiffResult
}

object CaptureDiff {
    const val MAX_TEXT_LINES = 500
    const val MAX_BYTE_DIFF_ROWS = 256

    private data class RawOp(
        val kind: DiffKind,
        val leftIndex: Int?,
        val rightIndex: Int?,
    )

    fun compute(
        left: CaptureDiffInput,
        right: CaptureDiffInput,
    ): CaptureDiffResult {
        val leftIsText = isProbablyText(left.bytes, left.textHint)
        val rightIsText = isProbablyText(right.bytes, right.textHint)
        return if (leftIsText && rightIsText) {
            CaptureDiffResult.Text(diffLines(splitLines(left.bytes), splitLines(right.bytes)))
        } else {
            CaptureDiffResult.Bytes(diffBytes(left.bytes, right.bytes))
        }
    }

    fun isProbablyText(bytes: ByteArray, textHint: Boolean = false): Boolean {
        if (textHint) return true
        if (bytes.isEmpty()) return true
        var hasHighByte = false
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            when {
                value in 0x20..0x7E -> Unit
                value == 0x09 || value == 0x0A || value == 0x0D -> Unit
                value >= 0x80 -> hasHighByte = true
                else -> return false
            }
        }
        if (!hasHighByte) return true
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun splitLines(bytes: ByteArray): List<String> {
        if (bytes.isEmpty()) return emptyList()
        val text = bytes.toString(Charsets.UTF_8)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        if (text.isEmpty()) return emptyList()
        val trimmed = if (text.endsWith("\n")) text.dropLast(1) else text
        return trimmed.split('\n')
    }

    fun diffLines(leftLines: List<String>, rightLines: List<String>): TextDiff {
        val leftTruncated = leftLines.size > MAX_TEXT_LINES
        val rightTruncated = rightLines.size > MAX_TEXT_LINES
        val left = if (leftTruncated) leftLines.take(MAX_TEXT_LINES) else leftLines
        val right = if (rightTruncated) rightLines.take(MAX_TEXT_LINES) else rightLines
        val n = left.size
        val m = right.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i][j] = if (left[i] == right[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val ops = mutableListOf<RawOp>()
        var i = 0
        var j = 0
        while (i < n || j < m) {
            when {
                i < n && j < m && left[i] == right[j] -> {
                    ops += RawOp(DiffKind.EQUAL, i, j)
                    i += 1
                    j += 1
                }

                j >= m || (i < n && dp[i + 1][j] >= dp[i][j + 1]) -> {
                    ops += RawOp(DiffKind.LEFT_ONLY, i, null)
                    i += 1
                }

                else -> {
                    ops += RawOp(DiffKind.RIGHT_ONLY, null, j)
                    j += 1
                }
            }
        }
        val added = ops.count { it.kind == DiffKind.RIGHT_ONLY }
        val removed = ops.count { it.kind == DiffKind.LEFT_ONLY }
        val rows = mutableListOf<TextDiffRow>()
        var index = 0
        while (index < ops.size) {
            val op = ops[index]
            if (op.kind == DiffKind.EQUAL) {
                val leftIndex = op.leftIndex ?: 0
                val rightIndex = op.rightIndex ?: 0
                rows += TextDiffRow(
                    leftLineNumber = leftIndex + 1,
                    leftText = left[leftIndex],
                    rightLineNumber = rightIndex + 1,
                    rightText = right[rightIndex],
                    kind = DiffKind.EQUAL,
                )
                index += 1
            } else {
                val deleted = mutableListOf<Int>()
                val inserted = mutableListOf<Int>()
                while (index < ops.size && ops[index].kind != DiffKind.EQUAL) {
                    val current = ops[index]
                    if (current.kind == DiffKind.LEFT_ONLY) {
                        current.leftIndex?.let { deleted += it }
                    } else {
                        current.rightIndex?.let { inserted += it }
                    }
                    index += 1
                }
                val count = maxOf(deleted.size, inserted.size)
                for (pairIndex in 0 until count) {
                    val leftIndex = deleted.getOrNull(pairIndex)
                    val rightIndex = inserted.getOrNull(pairIndex)
                    val kind = when {
                        leftIndex != null && rightIndex != null -> DiffKind.CHANGED
                        leftIndex != null -> DiffKind.LEFT_ONLY
                        else -> DiffKind.RIGHT_ONLY
                    }
                    rows += TextDiffRow(
                        leftLineNumber = leftIndex?.plus(1),
                        leftText = leftIndex?.let { left[it] },
                        rightLineNumber = rightIndex?.plus(1),
                        rightText = rightIndex?.let { right[it] },
                        kind = kind,
                    )
                }
            }
        }
        return TextDiff(
            rows = rows,
            addedLines = added,
            removedLines = removed,
            truncated = leftTruncated || rightTruncated,
        )
    }

    fun diffBytes(left: ByteArray, right: ByteArray): ByteDiff {
        val maxSize = maxOf(left.size, right.size)
        val rows = mutableListOf<ByteDiffRow>()
        var totalDiffering = 0
        for (offset in 0 until maxSize) {
            val leftByte = if (offset < left.size) left[offset].toInt() and 0xFF else null
            val rightByte = if (offset < right.size) right[offset].toInt() and 0xFF else null
            if (leftByte == rightByte) continue
            totalDiffering += 1
            if (rows.size < MAX_BYTE_DIFF_ROWS) {
                val kind = when {
                    leftByte != null && rightByte != null -> DiffKind.CHANGED
                    leftByte != null -> DiffKind.LEFT_ONLY
                    else -> DiffKind.RIGHT_ONLY
                }
                rows += ByteDiffRow(
                    offset = offset,
                    leftHex = leftByte?.let { hexByte(it) },
                    rightHex = rightByte?.let { hexByte(it) },
                    leftAscii = leftByte?.let { asciiByte(it) },
                    rightAscii = rightByte?.let { asciiByte(it) },
                    kind = kind,
                )
            }
        }
        return ByteDiff(
            leftSize = left.size,
            rightSize = right.size,
            totalDifferingOffsets = totalDiffering,
            rows = rows,
            truncated = totalDiffering > MAX_BYTE_DIFF_ROWS,
        )
    }

    fun formatReport(
        left: CaptureDiffInput,
        right: CaptureDiffInput,
        result: CaptureDiffResult,
    ): String = buildString {
        appendLine("CAPTURE DIFF")
        appendLine("LEFT: ${left.label}")
        appendLine("RIGHT: ${right.label}")
        when (result) {
            is CaptureDiffResult.Text -> {
                val diff = result.diff
                appendLine("MODE: TEXT (line-by-line side-by-side)")
                appendLine(
                    "Lines: +${diff.addedLines} -${diff.removedLines} · rows ${diff.rows.size}" +
                        if (diff.truncated) " · truncated" else "",
                )
                if (diff.rows.isEmpty()) {
                    appendLine("No line differences.")
                } else {
                    diff.rows.forEach { row ->
                        val marker = when (row.kind) {
                            DiffKind.EQUAL -> " "
                            DiffKind.CHANGED -> "~"
                            DiffKind.LEFT_ONLY -> "-"
                            DiffKind.RIGHT_ONLY -> "+"
                        }
                        appendLine(
                            "$marker L${row.leftLineNumber ?: "-"}: ${row.leftText ?: "(none)"} | " +
                                "R${row.rightLineNumber ?: "-"}: ${row.rightText ?: "(none)"}",
                        )
                    }
                }
            }

            is CaptureDiffResult.Bytes -> {
                val diff = result.diff
                appendLine("MODE: BINARY (offset-by-offset)")
                appendLine("Sizes: left=${diff.leftSize} bytes · right=${diff.rightSize} bytes")
                appendLine(
                    "Differing offsets: ${diff.totalDifferingOffsets}" +
                        if (diff.truncated) " (showing first ${diff.rows.size})" else "",
                )
                if (diff.rows.isEmpty()) {
                    appendLine("No byte differences.")
                } else {
                    diff.rows.forEach { row ->
                        appendLine(
                            String.format(
                                Locale.US,
                                "0x%08X  L %-4s (%s)  R %-4s (%s)  [%s]",
                                row.offset,
                                row.leftHex ?: "--",
                                row.leftAscii ?: ".",
                                row.rightHex ?: "--",
                                row.rightAscii ?: ".",
                                row.kind.name,
                            ),
                        )
                    }
                }
            }
        }
    }.trimEnd()

    private fun hexByte(value: Int): String = String.format(Locale.US, "%02X", value)

    private fun asciiByte(value: Int): String =
        if (value in 0x20..0x7E) value.toChar().toString() else "."
}
