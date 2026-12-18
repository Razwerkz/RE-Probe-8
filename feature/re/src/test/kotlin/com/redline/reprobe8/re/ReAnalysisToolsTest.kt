package com.redline.reprobe8.re

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReAnalysisToolsTest {

    @Test
    fun `shannon entropy covers empty low and uniform byte distributions`() {
        assertEquals(0.0, ReAnalysisTools.shannonEntropy(ByteArray(0)), 0.0001)
        assertEquals(0.0, ReAnalysisTools.shannonEntropy(ByteArray(256)), 0.0001)
        assertEquals(1.0, ReAnalysisTools.shannonEntropy("ab".repeat(128).toByteArray()), 0.0001)
        val allBytes = ByteArray(256) { it.toByte() }
        assertEquals(8.0, ReAnalysisTools.shannonEntropy(allBytes), 0.0001)
    }

    @Test
    fun `entropy profile computes block regions and flags high entropy`() {
        val data = ByteArray(256) { it.toByte() } + ByteArray(256)
        val profile = ReAnalysisTools.entropyProfile(data, blockSize = 256)
        assertEquals(256, profile.blockSize)
        assertEquals(listOf(8.0, 0.0), profile.blockEntropy)
        assertEquals(listOf(0), profile.highEntropyBlocks)
        assertTrue(profile.hasHighEntropyRegions)
        assertFalse(profile.overallHighEntropy)
        assertEquals(ReAnalysisTools.shannonEntropy(data), profile.overall, 0.0001)

        val highOnly = ReAnalysisTools.entropyProfile(ByteArray(256) { it.toByte() })
        assertTrue(highOnly.overallHighEntropy)
        assertTrue(highOnly.hasHighEntropyRegions)

        val empty = ReAnalysisTools.entropyProfile(ByteArray(0))
        assertEquals(0.0, empty.overall, 0.0001)
        assertTrue(empty.blockEntropy.isEmpty())
        assertFalse(empty.hasHighEntropyRegions)
    }

    @Test
    fun `hash and crc calculators match standard vectors`() {
        val hashes = ReAnalysisTools.hashes("123456789".toByteArray())
        assertEquals("25F9E794323B453885F5181F1B624D0B", hashes.md5)
        assertEquals("15E2B0D3C33891EBB0F1EF609EC419420C20E320CE94C65FBC8C3312448EB225", hashes.sha256)
        assertEquals("CBF43926", hashes.crc32)
        assertEquals("29B1", hashes.crc16Ccitt)
        assertEquals("F4", hashes.crc8)

        assertEquals(0xCBF43926L, ReAnalysisTools.crc32Value("123456789".toByteArray()))
        assertEquals(0x29B1, ReAnalysisTools.crc16CcittValue("123456789".toByteArray()))
        assertEquals(0xF4, ReAnalysisTools.crc8Value("123456789".toByteArray()))
        assertEquals(0L, ReAnalysisTools.crc32Value(ByteArray(0)))
        assertEquals(0xFFFF, ReAnalysisTools.crc16CcittValue(ByteArray(0)))
        assertEquals(0, ReAnalysisTools.crc8Value(ByteArray(0)))
    }

    @Test
    fun `analysis attaches entropy and hash summaries`() {
        val analysis = ReEngine.analyze("123456789".toByteArray())
        assertEquals("25F9E794323B453885F5181F1B624D0B", analysis.hashes.md5)
        assertEquals("CBF43926", analysis.hashes.crc32)
        assertEquals("29B1", analysis.hashes.crc16Ccitt)
        assertEquals("F4", analysis.hashes.crc8)
        assertTrue(analysis.entropy.overall > 0.0)
        assertEquals(1, analysis.entropy.blockEntropy.size)
        assertEquals(analysis.entropy.overall, ReEngine.entropyProfile("123456789".toByteArray()).overall, 0.0001)
        assertEquals(analysis.hashes, ReEngine.hashes("123456789".toByteArray()))
    }

    @Test
    fun `calculator input parses ascii and hex with validation`() {
        assertEquals(
            "Hello",
            ReAnalysisTools.parseCalculatorInput("Hello", CalculatorInputMode.ASCII).getOrThrow().toString(Charsets.UTF_8),
        )
        val hex = ReAnalysisTools.parseCalculatorInput("4f 4b 0x21", CalculatorInputMode.HEX).getOrThrow()
        assertEquals("OK!", hex.toString(Charsets.UTF_8))
        assertTrue(ReAnalysisTools.parseCalculatorInput("", CalculatorInputMode.HEX).isSuccess)
        assertTrue(ReAnalysisTools.parseCalculatorInput("4", CalculatorInputMode.HEX).isFailure)
        val invalid = ReAnalysisTools.parseCalculatorInput("zz", CalculatorInputMode.HEX)
        assertTrue(invalid.isFailure)
        assertFalse(invalid.exceptionOrNull()?.message.isNullOrBlank())
        assertEquals(0, ReAnalysisTools.parseCalculatorInput("", CalculatorInputMode.ASCII).getOrThrow().size)
    }
}
