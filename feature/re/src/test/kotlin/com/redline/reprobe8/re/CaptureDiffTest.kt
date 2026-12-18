package com.redline.reprobe8.re

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureDiffTest {

    @Test
    fun `text diff builds side by side rows with change counts`() {
        val left = CaptureDiffInput(
            label = "left.txt",
            bytes = "alpha\nbeta\ngamma".toByteArray(),
            textHint = true,
        )
        val right = CaptureDiffInput(
            label = "right.txt",
            bytes = "alpha\nBETA\ngamma\ndelta".toByteArray(),
            textHint = true,
        )

        val result = CaptureDiff.compute(left, right)
        assertTrue(result is CaptureDiffResult.Text)
        val diff = (result as CaptureDiffResult.Text).diff
        assertFalse(diff.truncated)
        assertEquals(1, diff.removedLines)
        assertEquals(2, diff.addedLines)
        assertEquals(
            listOf(DiffKind.EQUAL, DiffKind.CHANGED, DiffKind.EQUAL, DiffKind.RIGHT_ONLY),
            diff.rows.map { it.kind },
        )
        assertEquals(1, diff.rows[0].leftLineNumber)
        assertEquals("alpha", diff.rows[0].rightText)
        assertEquals(2, diff.rows[1].leftLineNumber)
        assertEquals("beta", diff.rows[1].leftText)
        assertEquals(2, diff.rows[1].rightLineNumber)
        assertEquals("BETA", diff.rows[1].rightText)
        assertNull(diff.rows[3].leftText)
        assertEquals(4, diff.rows[3].rightLineNumber)
        assertEquals("delta", diff.rows[3].rightText)

        val report = CaptureDiff.formatReport(left, right, result)
        assertTrue(report.contains("MODE: TEXT"))
        assertTrue(report.contains("~ L2: beta | R2: BETA"))
        assertTrue(report.contains("+ L-: (none) | R4: delta"))
    }

    @Test
    fun `binary diff lists differing offsets and handles size changes`() {
        val left = CaptureDiffInput("left.bin", byteArrayOf(0x01, 0x02, 0x03))
        val right = CaptureDiffInput("right.bin", byteArrayOf(0x01, 0xFF.toByte(), 0x03, 0x04))

        val result = CaptureDiff.compute(left, right)
        assertTrue(result is CaptureDiffResult.Bytes)
        val diff = (result as CaptureDiffResult.Bytes).diff
        assertEquals(3, diff.leftSize)
        assertEquals(4, diff.rightSize)
        assertEquals(2, diff.totalDifferingOffsets)
        assertFalse(diff.truncated)
        assertEquals(2, diff.rows.size)
        assertEquals(1, diff.rows[0].offset)
        assertEquals("02", diff.rows[0].leftHex)
        assertEquals("FF", diff.rows[0].rightHex)
        assertEquals(DiffKind.CHANGED, diff.rows[0].kind)
        assertEquals(3, diff.rows[1].offset)
        assertNull(diff.rows[1].leftHex)
        assertEquals("04", diff.rows[1].rightHex)
        assertEquals(DiffKind.RIGHT_ONLY, diff.rows[1].kind)

        val report = CaptureDiff.formatReport(left, right, result)
        assertTrue(report.contains("MODE: BINARY"))
        assertTrue(report.contains("0x00000001  L 02"))
        assertTrue(report.contains("R FF"))
        assertTrue(report.contains("0x00000003"))
    }

    @Test
    fun `identical captures produce empty diffs`() {
        val text = CaptureDiffInput("a", "same\nline\n".toByteArray(), textHint = true)
        val textResult = CaptureDiff.compute(text, text.copy(label = "b"))
        val textDiff = (textResult as CaptureDiffResult.Text).diff
        assertTrue(textDiff.rows.all { it.kind == DiffKind.EQUAL })
        assertEquals(0, textDiff.addedLines)
        assertEquals(0, textDiff.removedLines)

        val binary = CaptureDiffInput("a.bin", byteArrayOf(0, 1, 2))
        val byteResult = CaptureDiff.compute(binary, binary.copy(label = "b.bin"))
        val byteDiff = (byteResult as CaptureDiffResult.Bytes).diff
        assertEquals(0, byteDiff.totalDifferingOffsets)
        assertTrue(byteDiff.rows.isEmpty())
        assertTrue(CaptureDiff.formatReport(binary, binary.copy(label = "b.bin"), byteResult).contains("No byte differences."))
    }

    @Test
    fun `mode detection treats nul or control bytes as binary and normalizes crlf text`() {
        assertTrue(CaptureDiff.isProbablyText("USB DEVICE 1\n".toByteArray()))
        assertFalse(CaptureDiff.isProbablyText(byteArrayOf(0x12, 0x01, 0x00, 0x02)))
        assertTrue(CaptureDiff.isProbablyText(byteArrayOf(0x12, 0x01, 0x00, 0x02), textHint = true))

        val left = CaptureDiffInput("left", "one\r\ntwo\r\n".toByteArray())
        val right = CaptureDiffInput("right", "one\ntwo\n".toByteArray())
        val result = CaptureDiff.compute(left, right)
        assertTrue(result is CaptureDiffResult.Text)
        val diff = (result as CaptureDiffResult.Text).diff
        assertEquals(2, diff.rows.size)
        assertTrue(diff.rows.all { it.kind == DiffKind.EQUAL })
    }

    @Test
    fun `large diffs are bounded and marked truncated`() {
        val leftLines = (1..600).joinToString("\n") { "line $it" }
        val rightLines = (1..600).joinToString("\n") { "line $it" }
        val diff = CaptureDiff.diffLines(leftLines.split('\n'), rightLines.split('\n'))
        assertEquals(CaptureDiff.MAX_TEXT_LINES, diff.rows.size)
        assertTrue(diff.truncated)

        val leftBytes = ByteArray(300) { 0x00 }
        val rightBytes = ByteArray(300) { 0x01 }
        val byteDiff = CaptureDiff.diffBytes(leftBytes, rightBytes)
        assertEquals(300, byteDiff.totalDifferingOffsets)
        assertEquals(CaptureDiff.MAX_BYTE_DIFF_ROWS, byteDiff.rows.size)
        assertTrue(byteDiff.truncated)
        assertNotNull(byteDiff.rows.first())
    }
}
