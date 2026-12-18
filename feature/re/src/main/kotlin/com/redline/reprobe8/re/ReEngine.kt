package com.redline.reprobe8.re

import java.util.Locale

data class ReMagic(val name: String, val description: String)

data class StructField(
    val offset: Int,
    val size: Int,
    val name: String,
    val value: String,
)

data class ReAnalysis(
    val magic: ReMagic?,
    val size: Int,
    val hexLines: List<String>,
    val structFields: List<StructField>,
    val strings: List<String>,
    val entropy: EntropyProfile,
    val hashes: HashDigests,
)

object ReEngine {

    fun analyze(bytes: ByteArray, maxHexBytes: Int = 2048, maxStrings: Int = 200): ReAnalysis =
        ReAnalysis(
            magic = detectMagic(bytes),
            size = bytes.size,
            hexLines = hexDump(bytes, maxHexBytes),
            structFields = teardown(bytes),
            strings = extractStrings(bytes, minLength = 4, maxStrings = maxStrings),
            entropy = ReAnalysisTools.entropyProfile(bytes),
            hashes = ReAnalysisTools.hashes(bytes),
        )

    fun entropyProfile(
        bytes: ByteArray,
        blockSize: Int = ReAnalysisTools.ENTROPY_BLOCK_SIZE,
    ): EntropyProfile = ReAnalysisTools.entropyProfile(bytes, blockSize)

    fun hashes(bytes: ByteArray): HashDigests = ReAnalysisTools.hashes(bytes)

    fun hexDump(bytes: ByteArray, maxBytes: Int = 2048): List<String> {
        val limit = minOf(bytes.size, maxBytes.coerceAtLeast(0))
        val lines = mutableListOf<String>()
        var offset = 0
        while (offset < limit) {
            val chunk = minOf(16, limit - offset)
            val hex = StringBuilder()
            for (i in 0 until 16) {
                if (i < chunk) {
                    hex.append(String.format(Locale.US, "%02x ", bytes[offset + i].toInt() and 0xFF))
                } else {
                    hex.append("   ")
                }
                if (i == 7) hex.append(' ')
            }
            val ascii = buildString {
                for (i in 0 until chunk) {
                    val value = bytes[offset + i].toInt() and 0xFF
                    append(if (value in 0x20..0x7E) value.toChar() else '.')
                }
            }
            lines += String.format(
                Locale.US,
                "%08x  %-49s |%s|",
                offset,
                hex.toString().trimEnd(),
                ascii,
            )
            offset += chunk
        }
        return lines
    }

    fun detectMagic(bytes: ByteArray): ReMagic? {
        if (bytes.startsWith(0x7F, 0x45, 0x4C, 0x46)) return ReMagic("ELF", "Executable and Linkable Format")
        if (bytes.startsWith(0x4D, 0x5A)) return ReMagic("PE / DOS", "DOS MZ / PE executable")
        if (bytes.startsWith(0x64, 0x65, 0x78, 0x0A)) return ReMagic("DEX", "Android Dalvik executable")
        if (bytes.startsWith(0x50, 0x4B, 0x03, 0x04) ||
            bytes.startsWith(0x50, 0x4B, 0x05, 0x06) ||
            bytes.startsWith(0x50, 0x4B, 0x07, 0x08)
        ) return ReMagic("ZIP / APK", "ZIP archive or Android APK")
        if (bytes.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            return ReMagic("PNG", "Portable Network Graphics")
        }
        if (bytes.startsWith(0xFF, 0xD8, 0xFF)) return ReMagic("JPEG", "JPEG image")
        if (bytes.startsWith(0x25, 0x50, 0x44, 0x46, 0x2D)) return ReMagic("PDF", "Portable Document Format")
        if (bytes.startsWith(0x53, 0x51, 0x4C, 0x69, 0x74, 0x65, 0x20, 0x66, 0x6F, 0x72, 0x6D, 0x61, 0x74, 0x20, 0x33)) {
            return ReMagic("SQLite", "SQLite 3 database")
        }
        if (bytes.startsWith(0x1F, 0x8B)) return ReMagic("GZIP", "Gzip compressed stream")
        if (bytes.startsWith(0x00, 0x61, 0x73, 0x6D)) return ReMagic("WebAssembly", "WASM binary module")
        if (bytes.startsWith(0xFE, 0xED, 0xFA, 0xCE) ||
            bytes.startsWith(0xFE, 0xED, 0xFA, 0xCF) ||
            bytes.startsWith(0xCE, 0xFA, 0xED, 0xFE) ||
            bytes.startsWith(0xCF, 0xFA, 0xED, 0xFE) ||
            bytes.startsWith(0xCA, 0xFE, 0xBA, 0xBE)
        ) return ReMagic("Mach-O", "Mach-O binary or universal archive")
        if (bytes.startsWith(0x52, 0x49, 0x46, 0x46) && bytes.ascii(8, 4) == "WEBP") {
            return ReMagic("WebP", "WebP image")
        }
        return null
    }

    fun teardown(bytes: ByteArray): MutableList<StructField> {
        val fields = mutableListOf<StructField>()
        fun add(offset: Int, size: Int, name: String, value: String?) {
            if (value != null) fields += StructField(offset, size, name, value)
        }
        if (bytes.startsWith(0x7F, 0x45, 0x4C, 0x46)) {
            val elfClass = bytes.u8(4)
            val elfData = bytes.u8(5)
            val format = when {
                elfClass == 2 && elfData == 1 -> "ELF64 little-endian"
                elfClass == 2 && elfData == 2 -> "ELF64 big-endian"
                elfClass == 1 && elfData == 1 -> "ELF32 little-endian"
                elfClass == 1 && elfData == 2 -> "ELF32 big-endian"
                else -> null
            }
            add(0, 4, "format", format)
            if (format == null) return fields
            val little = elfData == 1
            fun u16(o: Int) = if (little) bytes.u16le(o) else bytes.u16be(o)
            fun u32(o: Int) = if (little) bytes.u32le(o) else bytes.u32be(o)
            fun u64(o: Int) = if (little) bytes.u64le(o) else bytes.u64be(o)
            add(16, 2, "e_type", u16(16)?.let { "0x${hex(it, 4)} (${elfType(it)})" })
            add(18, 2, "e_machine", u16(18)?.let { "0x${hex(it, 4)} (${machineName(it)})" })
            if (elfClass == 2) {
                add(24, 8, "e_entry", u64(24)?.let { "0x${hexLong(it)}" })
                add(32, 8, "e_phoff", u64(32)?.let { "0x${hexLong(it)}" })
                add(40, 8, "e_shoff", u64(40)?.let { "0x${hexLong(it)}" })
                add(48, 4, "e_flags", u32(48)?.let { "0x${hex(it, 8)}" })
                add(52, 2, "e_ehsize", u16(52)?.toString())
                add(54, 2, "e_phentsize", u16(54)?.toString())
                add(56, 2, "e_phnum", u16(56)?.toString())
                add(58, 2, "e_shentsize", u16(58)?.toString())
                add(60, 2, "e_shnum", u16(60)?.toString())
                add(62, 2, "e_shstrndx", u16(62)?.toString())
            } else {
                add(24, 4, "e_entry", u32(24)?.let { "0x${hex(it, 8)}" })
                add(28, 4, "e_phoff", u32(28)?.let { "0x${hex(it, 8)}" })
                add(32, 4, "e_shoff", u32(32)?.let { "0x${hex(it, 8)}" })
                add(36, 4, "e_flags", u32(36)?.let { "0x${hex(it, 8)}" })
                add(40, 2, "e_ehsize", u16(40)?.toString())
                add(42, 2, "e_phentsize", u16(42)?.toString())
                add(44, 2, "e_phnum", u16(44)?.toString())
                add(46, 2, "e_shentsize", u16(46)?.toString())
                add(48, 2, "e_shnum", u16(48)?.toString())
                add(50, 2, "e_shstrndx", u16(50)?.toString())
            }
            return fields
        }
        if (bytes.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) {
            add(0, 8, "format", "PNG")
            add(8, 4, "ihdr_length", bytes.u32be(8)?.toString())
            add(12, 4, "chunk_type", bytes.ascii(12, 4))
            add(16, 4, "width", bytes.u32be(16)?.toString())
            add(20, 4, "height", bytes.u32be(20)?.toString())
            val bitDepth = bytes.u8(24)
            val colorType = bytes.u8(25)
            add(24, 1, "bit_depth", bitDepth?.toString())
            add(
                25,
                1,
                "color_type",
                if (bitDepth != null && colorType != null) {
                    "${bitDepth}-bit ${pngColorType(colorType)}"
                } else {
                    null
                },
            )
            return fields
        }
        if (bytes.startsWith(0x50, 0x4B, 0x03, 0x04)) {
            add(0, 4, "format", "ZIP local file header")
            add(4, 2, "version_needed", bytes.u16le(4)?.toString())
            add(6, 2, "flags", bytes.u16le(6)?.let { "0x${hex(it, 4)}" })
            add(8, 2, "compression", bytes.u16le(8)?.let { "$it (${zipMethod(it)})" })
            add(14, 4, "crc32", bytes.u32le(14)?.let { "0x${hex(it, 8)}" })
            add(18, 4, "compressed_size", bytes.u32le(18)?.toString())
            add(22, 4, "uncompressed_size", bytes.u32le(22)?.toString())
            add(26, 2, "filename_length", bytes.u16le(26)?.toString())
            add(28, 2, "extra_length", bytes.u16le(28)?.toString())
            return fields
        }
        if (bytes.startsWith(0x4D, 0x5A)) {
            add(0, 2, "format", "MZ / PE")
            val peOffset = bytes.u32le(0x3C)
            add(0x3C, 4, "pe_offset", peOffset?.let { "0x${hex(it, 8)}" })
            val pe = peOffset?.takeIf { it <= Int.MAX_VALUE }?.toInt()
            if (pe != null && bytes.ascii(pe, 4) == "PE\u0000\u0000") {
                val machine = bytes.u16le(pe + 4)
                add(pe + 4, 2, "machine", machine?.let { "0x${hex(it, 4)} (${machineName(it)})" })
                add(pe + 6, 2, "sections", bytes.u16le(pe + 6)?.toString())
                add(pe + 8, 4, "timestamp", bytes.u32le(pe + 8)?.let { "0x${hex(it, 8)}" })
            }
            return fields
        }
        if (bytes.startsWith(0x64, 0x65, 0x78, 0x0A)) {
            add(0, 4, "format", "DEX")
            add(4, 3, "version", bytes.ascii(4, 3))
            add(8, 4, "checksum", bytes.u32le(8)?.let { "0x${hex(it, 8)}" })
            add(32, 4, "file_size", bytes.u32le(32)?.toString())
            add(36, 4, "header_size", bytes.u32le(36)?.toString())
            add(56, 4, "string_ids_size", bytes.u32le(56)?.toString())
            add(60, 4, "string_ids_off", bytes.u32le(60)?.let { "0x${hex(it, 8)}" })
            add(64, 4, "type_ids_size", bytes.u32le(64)?.toString())
            add(68, 4, "type_ids_off", bytes.u32le(68)?.let { "0x${hex(it, 8)}" })
            add(72, 4, "proto_ids_size", bytes.u32le(72)?.toString())
            add(76, 4, "proto_ids_off", bytes.u32le(76)?.let { "0x${hex(it, 8)}" })
            add(80, 4, "field_ids_size", bytes.u32le(80)?.toString())
            add(84, 4, "field_ids_off", bytes.u32le(84)?.let { "0x${hex(it, 8)}" })
            add(88, 4, "method_ids_size", bytes.u32le(88)?.toString())
            add(92, 4, "method_ids_off", bytes.u32le(92)?.let { "0x${hex(it, 8)}" })
            add(96, 4, "class_defs_size", bytes.u32le(96)?.toString())
            add(100, 4, "class_defs_off", bytes.u32le(100)?.let { "0x${hex(it, 8)}" })
            add(104, 4, "data_size", bytes.u32le(104)?.toString())
            add(108, 4, "data_off", bytes.u32le(108)?.let { "0x${hex(it, 8)}" })
            return fields
        }
        if (bytes.startsWith(0x25, 0x50, 0x44, 0x46, 0x2D)) {
            add(0, 5, "format", "PDF")
            add(5, 3, "version", bytes.ascii(5, 3))
            return fields
        }
        if (bytes.startsWith(0x53, 0x51, 0x4C, 0x69, 0x74, 0x65, 0x20, 0x66, 0x6F, 0x72, 0x6D, 0x61, 0x74, 0x20, 0x33)) {
            add(0, 16, "format", "SQLite 3")
            add(16, 2, "page_size", bytes.u16be(16)?.toString())
            add(28, 4, "page_count", bytes.u32be(28)?.toString())
            return fields
        }
        if (bytes.startsWith(0x52, 0x49, 0x46, 0x46) && bytes.ascii(8, 4) == "WEBP") {
            add(0, 4, "format", "RIFF / WebP")
            add(4, 4, "riff_size", bytes.u32le(4)?.let { "$it bytes" })
            add(8, 4, "fourcc", bytes.ascii(8, 4))
            add(12, 4, "first_chunk", bytes.ascii(12, 4))
            return fields
        }
        if (bytes.isNotEmpty()) {
            val headerSize = minOf(16, bytes.size)
            add(
                0,
                headerSize,
                "header_hex",
                (0 until headerSize).joinToString(" ") {
                    String.format(Locale.US, "%02x", bytes[it].toInt() and 0xFF)
                },
            )
        }
        return fields
    }

    fun extractStrings(
        bytes: ByteArray,
        minLength: Int = 4,
        maxStrings: Int = 200,
        maxStringLength: Int = 200,
    ): List<String> {
        if (minLength <= 0 || maxStrings <= 0 || maxStringLength <= 0) return emptyList()
        val results = mutableListOf<String>()
        val current = StringBuilder()
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value in 0x20..0x7E) {
                if (current.length < maxStringLength) {
                    current.append(value.toChar())
                }
            } else {
                if (current.length >= minLength) {
                    results += current.toString()
                    if (results.size >= maxStrings) return results
                }
                current.clear()
            }
        }
        if (current.length >= minLength && results.size < maxStrings) results += current.toString()
        return results
    }

    private fun ByteArray.startsWith(vararg prefix: Int): Boolean {
        if (size < prefix.size) return false
        return prefix.indices.all { (this[it].toInt() and 0xFF) == (prefix[it] and 0xFF) }
    }

    private fun ByteArray.u8(offset: Int): Int? =
        if (offset in indices) this[offset].toInt() and 0xFF else null

    private fun ByteArray.u16le(offset: Int): Int? {
        val lo = u8(offset) ?: return null
        val hi = u8(offset + 1) ?: return null
        return lo or (hi shl 8)
    }

    private fun ByteArray.u16be(offset: Int): Int? {
        val hi = u8(offset) ?: return null
        val lo = u8(offset + 1) ?: return null
        return (hi shl 8) or lo
    }

    private fun ByteArray.u32le(offset: Int): Long? {
        var value = 0L
        for (i in 0 until 4) {
            val byte = u8(offset + i) ?: return null
            value = value or (byte.toLong() shl (8 * i))
        }
        return value
    }

    private fun ByteArray.u32be(offset: Int): Long? {
        var value = 0L
        for (i in 0 until 4) {
            val byte = u8(offset + i) ?: return null
            value = (value shl 8) or byte.toLong()
        }
        return value
    }

    private fun ByteArray.u64le(offset: Int): Long? {
        var value = 0L
        for (i in 0 until 8) {
            val byte = u8(offset + i) ?: return null
            value = value or (byte.toLong() shl (8 * i))
        }
        return value
    }

    private fun ByteArray.u64be(offset: Int): Long? {
        var value = 0L
        for (i in 0 until 8) {
            val byte = u8(offset + i) ?: return null
            value = (value shl 8) or byte.toLong()
        }
        return value
    }

    private fun ByteArray.ascii(offset: Int, length: Int): String? {
        if (offset < 0 || length <= 0) return null
        if (offset.toLong() + length.toLong() > size.toLong()) return null
        return String(this, offset, length, Charsets.US_ASCII)
    }

    private fun hex(value: Int, digits: Int): String = String.format(Locale.US, "%0${digits}X", value)

    private fun hex(value: Long, digits: Int): String = String.format(Locale.US, "%0${digits}X", value)

    private fun hexLong(value: Long): String = String.format(Locale.US, "%016X", value)

    private fun elfType(value: Int): String = when (value) {
        1 -> "REL"
        2 -> "EXEC"
        3 -> "DYN"
        4 -> "CORE"
        else -> "UNKNOWN"
    }

    private fun machineName(value: Int): String = when (value) {
        0x03 -> "EM_386"
        0x28 -> "EM_ARM"
        0x3E -> "EM_X86_64"
        0xB7 -> "EM_AARCH64"
        0xF3 -> "EM_RISCV"
        0x14C -> "IMAGE_FILE_MACHINE_I386"
        0x8664 -> "IMAGE_FILE_MACHINE_AMD64"
        0xAA64 -> "IMAGE_FILE_MACHINE_ARM64"
        else -> "UNKNOWN"
    }

    private fun pngColorType(value: Int): String = when (value) {
        0 -> "GRAYSCALE"
        2 -> "RGB"
        3 -> "INDEXED"
        4 -> "GRAYSCALE+ALPHA"
        6 -> "RGBA"
        else -> "TYPE_$value"
    }

    private fun zipMethod(value: Int): String = when (value) {
        0 -> "STORED"
        8 -> "DEFLATE"
        12 -> "BZIP2"
        14 -> "LZMA"
        93 -> "ZSTD"
        else -> "OTHER"
    }
}
