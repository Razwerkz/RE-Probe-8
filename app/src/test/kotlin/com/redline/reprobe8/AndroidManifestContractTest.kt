package com.redline.reprobe8

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidManifestContractTest {

    private fun manifestText(): String {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
        assertTrue("AndroidManifest.xml not found", manifest != null)
        return manifest!!.readText()
    }

    @Test
    fun `app backup is disabled so local inference history stays on device`() {
        val text = manifestText()
        assertTrue(
            "application must set android:allowBackup=\"false\"",
            text.contains("android:allowBackup=\"false\""),
        )
    }

    @Test
    fun `main activity handles keyboard config changes without recreation`() {
        val text = manifestText()
        val activityTag = Regex("""<activity\b[^>]*android:name="\.MainActivity"[^>]*>""")
            .find(text)?.value
        assertTrue("MainActivity declaration not found", activityTag != null)
        val configChanges = Regex("""android:configChanges="([^"]*)"""")
            .find(activityTag!!)?.groupValues?.get(1)
            ?: ""
        val tokens = configChanges.split('|').map { it.trim() }.toSet()
        assertTrue("configChanges must handle keyboard", tokens.contains("keyboard"))
        assertTrue("configChanges must handle keyboardHidden", tokens.contains("keyboardHidden"))
    }
}
