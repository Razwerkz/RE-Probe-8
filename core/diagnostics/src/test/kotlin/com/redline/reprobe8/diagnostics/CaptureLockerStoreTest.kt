package com.redline.reprobe8.diagnostics

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CaptureLockerStoreTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun store(
        maxRecords: Int = 100,
        maxTotalBytes: Long = 16L * 1024 * 1024,
    ): Pair<CaptureLockerStore, File> {
        val dir = File(tempFolder.root, "locker")
        return CaptureLockerStore(dir, maxRecords = maxRecords, maxTotalBytes = maxTotalBytes) to dir
    }

    @Test
    fun `saves and reloads text captures with metadata and tags`() {
        val (store, dir) = store()

        val saved = store.saveText(
            mode = "NETWORK",
            title = "Network probe report",
            text = """{"mode":"NETWORK"}""",
            mimeType = "application/json",
            tags = listOf("dns", "tls"),
            createdAtEpochMs = 1_700_000_000_000L,
        ).getOrThrow()

        assertTrue(saved.id.isNotBlank())
        assertEquals("NETWORK", saved.mode)
        assertEquals("Network probe report", saved.title)
        assertEquals("application/json", saved.mimeType)
        assertEquals("""{"mode":"NETWORK"}""", saved.textPayload)
        assertNull(saved.binaryFileName)
        assertEquals(listOf("dns", "tls"), saved.tags)
        assertEquals(1_700_000_000_000L, saved.createdAtEpochMs)

        val loaded = store.load()
        assertEquals(listOf(saved), loaded)
        assertTrue(File(dir, "index.json").exists())
        assertFalse(dir.walkTopDown().any { it.name.endsWith(".tmp") })
    }

    @Test
    fun `saves binary captures in blobs and reads them back`() {
        val (store, dir) = store()
        val bytes = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0x01, 0x02)

        val saved = store.saveBinary(
            mode = "USB",
            title = "Raw descriptors",
            bytes = bytes,
            fileName = "descriptors.bin",
            tags = listOf("usb"),
            createdAtEpochMs = 42L,
        ).getOrThrow()

        assertNull(saved.textPayload)
        assertNotNull(saved.binaryFileName)
        val blob = File(dir, "blobs/${saved.binaryFileName}")
        assertTrue(blob.exists())
        assertArrayEquals(bytes, blob.readBytes())
        assertArrayEquals(bytes, store.readBlob(saved))
        assertEquals(listOf(saved), store.load())
    }

    @Test
    fun `enforces record count cap newest first and deletes trimmed blobs`() {
        val (store, dir) = store(maxRecords = 3)
        val saved = (1..5).map { index ->
            store.saveBinary(
                mode = "USB",
                title = "capture-$index",
                bytes = byteArrayOf(index.toByte()),
                createdAtEpochMs = index.toLong(),
            ).getOrThrow()
        }

        val loaded = store.load()
        assertEquals(3, loaded.size)
        assertEquals(listOf("capture-5", "capture-4", "capture-3"), loaded.map { it.title })
        val blobDir = File(dir, "blobs")
        val existingBlobs = blobDir.listFiles()?.map { it.name }?.toSet().orEmpty()
        assertEquals(3, existingBlobs.size)
        assertTrue(saved.take(2).none { it.binaryFileName in existingBlobs })
    }

    @Test
    fun `enforces total byte cap by trimming oldest captures`() {
        val (store, dir) = store(maxTotalBytes = 1_500L)
        repeat(5) { index ->
            store.saveBinary(
                mode = "USB",
                title = "big-$index",
                bytes = ByteArray(300) { index.toByte() },
                createdAtEpochMs = index.toLong(),
            )
        }

        val totalBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        assertTrue("stored bytes $totalBytes must fit cap", totalBytes <= 1_500L)
        val loaded = store.load()
        assertTrue(loaded.isNotEmpty())
        assertEquals("big-4", loaded.first().title)
        assertEquals(loaded.size, File(dir, "blobs").listFiles()?.size ?: 0)
    }

    @Test
    fun `rejects a single capture larger than the byte cap without corrupting existing index`() {
        val (store, _) = store(maxTotalBytes = 500L)
        val original = store.saveText("NETWORK", "small", "ok").getOrThrow()

        val failed = store.saveBinary("USB", "huge", ByteArray(1_000))
        assertTrue(failed.isFailure)
        assertEquals(listOf(original), store.load())
    }

    @Test
    fun `quarantines corrupted index and recovers for later saves`() {
        val (store, dir) = store()
        File(dir, "index.json").apply {
            parentFile?.mkdirs()
            writeText("{broken json")
        }

        val result = store.loadResult()
        assertTrue(result.records.isEmpty())
        assertEquals(CaptureLockerIssue.CORRUPTED, result.issue)
        assertTrue(File(dir, "index.json.bak").exists())

        val fresh = store.saveText("RE", "fresh", "bytes").getOrThrow()
        assertEquals(listOf(fresh), store.load())
    }

    @Test
    fun `delete removes record and associated blob`() {
        val (store, dir) = store()
        val first = store.saveBinary("USB", "first", byteArrayOf(1)).getOrThrow()
        val second = store.saveText("NETWORK", "second", "hello").getOrThrow()

        assertFalse(store.delete("missing"))
        assertTrue(store.delete(first.id))
        assertEquals(listOf(second), store.load())
        assertFalse(File(dir, "blobs/${first.binaryFileName}").exists())
        assertFalse(store.delete(first.id))
    }
}
