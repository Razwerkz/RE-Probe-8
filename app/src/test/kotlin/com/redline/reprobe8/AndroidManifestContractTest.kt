package com.redline.reprobe8

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidManifestContractTest {

    @Test
    fun `app backup is disabled so local inference history stays on device`() {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
        assertTrue("AndroidManifest.xml not found", manifest != null)
        val text = manifest!!.readText()
        assertTrue(
            "application must set android:allowBackup=\"false\"",
            text.contains("android:allowBackup=\"false\""),
        )
    }
}
