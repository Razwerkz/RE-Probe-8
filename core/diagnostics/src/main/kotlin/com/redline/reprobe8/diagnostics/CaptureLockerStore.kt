package com.redline.reprobe8.diagnostics

import java.io.File
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val CAPTURE_LOCKER_FORMAT_VERSION = 1

enum class CaptureLockerIssue { CORRUPTED }

data class CaptureLockerLoadResult(
    val records: List<CaptureRecord>,
    val issue: CaptureLockerIssue? = null,
)

@Serializable
private data class CaptureLockerIndex(
    val version: Int = CAPTURE_LOCKER_FORMAT_VERSION,
    val records: List<CaptureRecord> = emptyList(),
)

/**
 * App-private Capture Locker store. Pure JVM: index metadata lives in
 * `index.json`, raw binary captures live in `blobs/`, and writes use temp-file
 * rename so a crash cannot leave a half-written index.
 */
class CaptureLockerStore(
    private val dir: File,
    private val maxRecords: Int = 100,
    private val maxTotalBytes: Long = 16L * 1024 * 1024,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val indexFile = File(dir, "index.json")
    private val blobsDir = File(dir, "blobs")

    @Volatile
    private var reportedIssue: CaptureLockerIssue? = null

    val lastLoadIssue: CaptureLockerIssue? get() = reportedIssue

    @Synchronized
    fun loadResult(): CaptureLockerLoadResult {
        if (!indexFile.exists()) {
            reportedIssue = null
            return CaptureLockerLoadResult(emptyList())
        }
        val parsed = runCatching {
            val text = indexFile.readText(Charsets.UTF_8)
            if (text.isBlank()) return@runCatching null
            json.decodeFromString<CaptureLockerIndex>(text)
        }.getOrNull()
        if (parsed == null || parsed.version != CAPTURE_LOCKER_FORMAT_VERSION) {
            quarantineCorruptedIndex()
            reportedIssue = CaptureLockerIssue.CORRUPTED
            return CaptureLockerLoadResult(emptyList(), CaptureLockerIssue.CORRUPTED)
        }
        reportedIssue = null
        return CaptureLockerLoadResult(parsed.records)
    }

    fun load(): List<CaptureRecord> = loadResult().records

    @Synchronized
    fun saveText(
        mode: String,
        title: String,
        text: String,
        mimeType: String = "application/json",
        tags: List<String> = emptyList(),
        createdAtEpochMs: Long = clock(),
    ): Result<CaptureRecord> = save(
        CaptureRecord(
            id = UUID.randomUUID().toString(),
            mode = mode.trim().ifEmpty { "UNKNOWN" },
            title = title.trim().ifEmpty { "Untitled capture" },
            createdAtEpochMs = createdAtEpochMs,
            mimeType = mimeType,
            textPayload = text,
            binaryFileName = null,
            tags = tags.map { it.trim() }.filter { it.isNotEmpty() },
        ),
        payloadBytes = null,
    )

    @Synchronized
    fun saveBinary(
        mode: String,
        title: String,
        bytes: ByteArray,
        fileName: String = "capture.bin",
        mimeType: String = "application/octet-stream",
        tags: List<String> = emptyList(),
        createdAtEpochMs: Long = clock(),
    ): Result<CaptureRecord> {
        val id = UUID.randomUUID().toString()
        val blobName = "$id.bin"
        return save(
            CaptureRecord(
                id = id,
                mode = mode.trim().ifEmpty { "UNKNOWN" },
                title = title.trim().ifEmpty { fileName.trim().ifEmpty { "Binary capture" } },
                createdAtEpochMs = createdAtEpochMs,
                mimeType = mimeType,
                textPayload = null,
                binaryFileName = blobName,
                tags = tags.map { it.trim() }.filter { it.isNotEmpty() },
            ),
            payloadBytes = bytes,
        )
    }

    @Synchronized
    fun save(record: CaptureRecord, payloadBytes: ByteArray? = null): Result<CaptureRecord> = runCatching {
        require(maxRecords > 0) { "Capture locker capacity is zero." }
        require(maxTotalBytes > 0L) { "Capture locker byte limit is zero." }
        if (payloadBytes != null) {
            require(payloadBytes.size.toLong() <= maxTotalBytes) {
                "Capture payload exceeds locker byte limit."
            }
        }
        require(
            payloadBytes != null || record.binaryFileName == null,
        ) { "Binary capture payload is missing." }

        val existing = loadResult().records.filterNot { it.id == record.id }
        val normalized = if (payloadBytes != null) {
            record.copy(binaryFileName = record.binaryFileName ?: "${record.id}.bin")
        } else {
            record.copy(binaryFileName = null)
        }
        val candidates = (listOf(normalized) + existing).toMutableList()
        while (candidates.size > maxRecords) {
            candidates.removeAt(candidates.lastIndex)
        }
        while (candidates.size > 1 && estimateStoredBytes(candidates, normalized, payloadBytes) > maxTotalBytes) {
            candidates.removeAt(candidates.lastIndex)
        }
        val totalBytes = estimateStoredBytes(candidates, normalized, payloadBytes)
        require(totalBytes <= maxTotalBytes) { "Capture exceeds locker byte limit." }

        dir.mkdirs()
        blobsDir.mkdirs()
        val blobFile = if (payloadBytes != null) {
            File(blobsDir, normalized.binaryFileName ?: "${normalized.id}.bin").also { file ->
                writeBytesAtomically(file, payloadBytes)
            }
        } else {
            null
        }
        try {
            writeTextAtomically(indexFile, serializeIndex(candidates))
        } catch (error: Throwable) {
            if (blobFile != null) deleteBestEffort(blobFile)
            throw error
        }
        cleanupUnreferencedBlobs(candidates)
        reportedIssue = null
        normalized
    }

    @Synchronized
    fun delete(id: String): Boolean {
        val current = loadResult().records
        val removed = current.firstOrNull { it.id == id } ?: return false
        val remaining = current.filterNot { it.id == id }
        return try {
            dir.mkdirs()
            writeTextAtomically(indexFile, serializeIndex(remaining))
            removed.binaryFileName?.let { name ->
                deleteBestEffort(File(blobsDir, name))
            }
            cleanupUnreferencedBlobs(remaining)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun blobFile(record: CaptureRecord): File? =
        record.binaryFileName?.let { File(blobsDir, it) }

    fun readBlob(record: CaptureRecord): ByteArray? {
        val file = blobFile(record) ?: return null
        if (!file.isFile) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    private fun estimateStoredBytes(
        records: List<CaptureRecord>,
        newRecord: CaptureRecord,
        newPayloadBytes: ByteArray?,
    ): Long {
        val indexBytes = serializeIndex(records).toByteArray(Charsets.UTF_8).size.toLong()
        val blobBytes = records.sumOf { record ->
            val name = record.binaryFileName ?: return@sumOf 0L
            if (record.id == newRecord.id && newPayloadBytes != null) {
                newPayloadBytes.size.toLong()
            } else {
                val file = File(blobsDir, name)
                if (file.isFile) file.length() else 0L
            }
        }
        return indexBytes + blobBytes
    }

    private fun cleanupUnreferencedBlobs(records: List<CaptureRecord>) {
        if (!blobsDir.isDirectory) return
        val referenced = records.mapNotNull { it.binaryFileName }.toSet()
        blobsDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".tmp") || file.name !in referenced) {
                deleteBestEffort(file)
            }
        }
    }

    private fun deleteBestEffort(file: File) {
        try {
            file.delete()
        } catch (_: Throwable) {
            // Best-effort cleanup.
        }
    }

    private fun quarantineCorruptedIndex() {
        val backup = File(dir, "index.json.bak")
        try {
            if (backup.exists()) backup.delete()
            if (!indexFile.renameTo(backup)) {
                indexFile.copyTo(backup, overwrite = true)
                indexFile.delete()
            }
        } catch (_: Throwable) {
            // Best-effort quarantine; a later save can still replace the index.
        }
    }

    private fun serializeIndex(records: List<CaptureRecord>): String =
        json.encodeToString(CaptureLockerIndex(records = records))

    private fun writeTextAtomically(target: File, text: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeText(text, Charsets.UTF_8)
            replaceFile(temp, target)
        } catch (error: Throwable) {
            deleteBestEffort(temp)
            throw error
        }
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeBytes(bytes)
            replaceFile(temp, target)
        } catch (error: Throwable) {
            deleteBestEffort(temp)
            throw error
        }
    }

    private fun replaceFile(temp: File, target: File) {
        if (temp.renameTo(target)) return
        temp.copyTo(target, overwrite = true)
        temp.delete()
    }

    private companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }
}
