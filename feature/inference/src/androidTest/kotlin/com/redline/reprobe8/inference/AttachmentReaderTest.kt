package com.redline.reprobe8.inference

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AttachmentReaderTest {

    private val context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun testDir(): File = File(context.cacheDir, "attachment-tests").apply { mkdirs() }

    @Test
    fun readsUtf8FileUriAndSanitizesDisplayName() {
        val file = File(testDir(), "notes.txt").apply { writeText("hello") }
        try {
            val result = readAttachment(context, Uri.fromFile(file))
            assertTrue(result is AttachmentReadResult.Success)
            val success = result as AttachmentReadResult.Success
            assertEquals("notes.txt", success.name)
            assertEquals("hello", success.bytes.toString(Charsets.UTF_8))
        } finally {
            file.delete()
        }
    }

    @Test
    fun oversizedStreamReportsOverLimitInsteadOf65KiBSentinel() {
        val file = File(testDir(), "huge.txt").apply {
            writeBytes(ByteArray(MAX_ATTACHMENT_BYTES + 16_384) { 'a'.code.toByte() })
        }
        try {
            val result = readAttachment(context, Uri.fromFile(file))
            assertTrue(result is AttachmentReadResult.Failure)
            val message = (result as AttachmentReadResult.Failure).message
            assertTrue(message.contains("too large"))
            assertTrue(message.contains("over 64 KiB"))
            assertFalse(message.contains("65 KiB"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun providerDeclaredSizeAndDisplayNameAreUsedBeforeReading() {
        val file = File(testDir(), "provider-huge.txt").apply {
            writeBytes(ByteArray(5 * 1024 * 1024) { 'b'.code.toByte() })
        }
        try {
            val uri = FileProvider.getUriForFile(
                context,
                "com.redline.reprobe8.inference.test.files",
                file,
            )
            val result = readAttachment(context, uri)
            assertTrue(result is AttachmentReadResult.Failure)
            val message = (result as AttachmentReadResult.Failure).message
            assertTrue(message.contains("5.0 MiB"))
            assertTrue(message.contains("64 KiB"))
        } finally {
            file.delete()
        }
    }
}
