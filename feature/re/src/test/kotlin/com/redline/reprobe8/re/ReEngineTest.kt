package com.redline.reprobe8.re

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReEngineTest {

    @Test
    fun `hex dump formats offsets hex bytes and ascii`() {
        val lines = ReEngine.hexDump("Hello!".toByteArray(), maxBytes = 16)
        assertEquals(1, lines.size)
        assertTrue(lines[0].startsWith("00000000  48 65 6c 6c 6f 21"))
        assertTrue(lines[0].contains("|Hello!|"))
    }

    @Test
    fun `detects and tears down elf64 header`() {
        val bytes = ByteArray(64)
        bytes[0] = 0x7F; bytes[1] = 'E'.code.toByte(); bytes[2] = 'L'.code.toByte(); bytes[3] = 'F'.code.toByte()
        bytes[4] = 2 // 64-bit
        bytes[5] = 1 // little endian
        bytes[16] = 2 // ET_EXEC
        bytes[18] = 0x3E // EM_X86_64
        bytes[24] = 0x00; bytes[25] = 0x10; bytes[26] = 0x40 // entry 0x401000
        val analysis = ReEngine.analyze(bytes)
        assertEquals("ELF", analysis.magic?.name)
        val fields = analysis.structFields.associate { it.name to it.value }
        assertEquals("ELF64 little-endian", fields["format"])
        assertEquals("0x003E (EM_X86_64)", fields["e_machine"])
        assertEquals("0x0000000000401000", fields["e_entry"])
    }

    @Test
    fun `detects and tears down png ihdr`() {
        val bytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D,
            0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x07, 0x80.toByte(),
            0x00, 0x00, 0x04, 0x38,
            8, 6, 0, 0, 0,
        )
        val analysis = ReEngine.analyze(bytes)
        assertEquals("PNG", analysis.magic?.name)
        val fields = analysis.structFields.associate { it.name to it.value }
        assertEquals("1920", fields["width"])
        assertEquals("1080", fields["height"])
        assertEquals("8-bit RGBA", fields["color_type"])
    }

    @Test
    fun `detects zip apk and extracts strings`() {
        val text = "hello_world\u0000\u0001\u0002second-string".toByteArray()
        val zip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x08, 0x00) + ByteArray(30)
        val analysis = ReEngine.analyze(zip + text)
        assertEquals("ZIP / APK", analysis.magic?.name)
        val fields = analysis.structFields.associate { it.name to it.value }
        assertEquals("8 (DEFLATE)", fields["compression"])
        val strings = ReEngine.extractStrings(text, minLength = 4)
        assertTrue(strings.contains("hello_world"))
        assertTrue(strings.contains("second-string"))
    }

    @Test
    fun `truncated files do not throw and still identify magic`() {
        val analysis = ReEngine.analyze(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        assertNotNull(analysis.magic)
        assertEquals("ELF", analysis.magic?.name)
        assertFalse(analysis.hexLines.isEmpty())
    }
}
