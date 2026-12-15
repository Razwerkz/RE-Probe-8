package com.redline.reprobe8.camera

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.ar.core.ArCoreApk
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArCoreAvailabilityTest {

    @Test
    fun arCoreIsAvailableOnThisDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val availability = ArCoreApk.getInstance().checkAvailability(context)
        assertTrue(
            "ARCore availability was $availability",
            availability == ArCoreApk.Availability.SUPPORTED_INSTALLED ||
                availability == ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD ||
                availability == ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED,
        )
    }
}
