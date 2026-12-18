package com.redline.reprobe8.re

import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ln

enum class CalculatorInputMode { ASCII, HEX }

data class EntropyProfile(
    val overall: Double,
    val blockSize: Int,
    val blockEntropy: List<Double>,
    val highEntropyBlocks: List<Int>,
    val hasHighEntropyRegions: Boolean,
    val overallHighEntropy: Boolean,
)

data class HashDigests(
    val md5: String,
    val sha256: String,
    val crc32: String,
    val crc16Ccitt: String,
    val crc8: String,
)

object ReAnalysisTools {
    const val ENTROPY_BLOCK_SIZE = 256
    const val HIGH_ENTROPY_THRESHOLD = 7.2

    fun shannonEntropy(bytes: ByteArray): Double {
        if (bytes.isEmpty()) return 0.0
        val counts = IntArray(256)
        for (byte in bytes) {
            counts[byte.toInt() and 0xFF]++
        }
        val total = bytes.size.toDouble()
        var entropy = 0.0
        for (count in counts) {
            if (count == 0) continue
            val probability = count / total
            entropy -= probability * (ln(probability) / ln(2.0))
        }
        return entropy.coerceIn(0.0, 8.0)
    }

    fun entropyProfile(
        bytes: ByteArray,
        blockSize: Int = ENTROPY_BLOCK_SIZE,
    ): EntropyProfile {
        val size = blockSize.coerceAtLeast(1)
        val blocks = if (bytes.isEmpty()) {
            emptyList()
        } else {
            (0 until bytes.size step size).map { start ->
                val end = minOf(start + size, bytes.size)
                shannonEntropy(bytes.copyOfRange(start, end))
            }
        }
        val highBlocks = blocks.indices.filter { index ->
            blocks[index] >= HIGH_ENTROPY_THRESHOLD
        }
        val overall = shannonEntropy(bytes)
        return EntropyProfile(
            overall = overall,
            blockSize = size,
            blockEntropy = blocks,
            highEntropyBlocks = highBlocks,
            hasHighEntropyRegions = highBlocks.isNotEmpty(),
            overallHighEntropy = overall >= HIGH_ENTROPY_THRESHOLD,
        )
    }

    fun crc32Value(bytes: ByteArray): Long {
        var crc = 0xFFFFFFFF.toInt()
        for (byte in bytes) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 1 != 0) {
                    (crc ushr 1) xor 0xEDB88320.toInt()
                } else {
                    crc ushr 1
                }
            }
        }
        return crc.inv().toLong() and 0xFFFFFFFFL
    }

    fun crc16CcittValue(bytes: ByteArray): Int {
        var crc = 0xFFFF
        for (byte in bytes) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) {
                    ((crc shl 1) xor 0x1021) and 0xFFFF
                } else {
                    (crc shl 1) and 0xFFFF
                }
            }
        }
        return crc and 0xFFFF
    }

    fun crc8Value(bytes: ByteArray): Int {
        var crc = 0
        for (byte in bytes) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if (crc and 0x80 != 0) {
                    ((crc shl 1) xor 0x07) and 0xFF
                } else {
                    (crc shl 1) and 0xFF
                }
            }
        }
        return crc and 0xFF
    }

    fun hashes(bytes: ByteArray): HashDigests = HashDigests(
        md5 = digestHex("MD5", bytes),
        sha256 = digestHex("SHA-256", bytes),
        crc32 = String.format(Locale.US, "%08X", crc32Value(bytes)),
        crc16Ccitt = String.format(Locale.US, "%04X", crc16CcittValue(bytes)),
        crc8 = String.format(Locale.US, "%02X", crc8Value(bytes)),
    )

    fun parseCalculatorInput(
        text: String,
        mode: CalculatorInputMode,
    ): Result<ByteArray> = when (mode) {
        CalculatorInputMode.ASCII -> Result.success(text.toByteArray(Charsets.UTF_8))
        CalculatorInputMode.HEX -> parseHexBytes(text)
    }

    private fun parseHexBytes(text: String): Result<ByteArray> {
        val tokens = text.trim()
        if (tokens.isEmpty()) return Result.success(ByteArray(0))
        val cleaned = tokens
            .replace("0x", "", ignoreCase = true)
            .replace(Regex("[\\s,;:_-]"), "")
        if (cleaned.isEmpty()) return Result.success(ByteArray(0))
        if (!cleaned.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
            return Result.failure(IllegalArgumentException("Hex input contains non-hex characters."))
        }
        if (cleaned.length % 2 != 0) {
            return Result.failure(IllegalArgumentException("Hex input must have an even number of digits."))
        }
        val bytes = ByteArray(cleaned.length / 2) { index ->
            cleaned.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
        return Result.success(bytes)
    }

    private fun digestHex(algorithm: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algorithm)
            .digest(bytes)
            .joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
}
