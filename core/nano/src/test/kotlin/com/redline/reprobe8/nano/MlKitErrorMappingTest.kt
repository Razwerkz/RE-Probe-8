package com.redline.reprobe8.nano

import com.google.mlkit.genai.common.GenAiException
import org.junit.Assert.assertEquals
import org.junit.Test

class MlKitErrorMappingTest {

    @Test
    fun `maps GenAiException codes to Nano error codes`() {
        val cases = listOf(
            GenAiException.ErrorCode.BUSY to NanoErrorCodes.BUSY,
            GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED to NanoErrorCodes.BATTERY_QUOTA,
            GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED to NanoErrorCodes.BACKGROUND_BLOCKED,
            GenAiException.ErrorCode.NOT_AVAILABLE to NanoErrorCodes.NOT_AVAILABLE,
            GenAiException.ErrorCode.NEEDS_SYSTEM_UPDATE to NanoErrorCodes.NEEDS_SYSTEM_UPDATE,
            GenAiException.ErrorCode.FEATURE_NOT_FOUND to NanoErrorCodes.FEATURE_NOT_FOUND,
            GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE to NanoErrorCodes.NOT_ENOUGH_DISK_SPACE,
            GenAiException.ErrorCode.REQUEST_TOO_LARGE to NanoErrorCodes.REQUEST_TOO_LARGE,
            GenAiException.ErrorCode.REQUEST_TOO_SMALL to NanoErrorCodes.REQUEST_TOO_SMALL,
            GenAiException.ErrorCode.AICORE_INCOMPATIBLE to NanoErrorCodes.AICORE_INCOMPATIBLE,
        )
        cases.forEach { (mlKitCode, expected) ->
            val mapped = GenAiException(null, mlKitCode).toNanoException()
            assertEquals(expected, mapped.code)
        }
    }
}
