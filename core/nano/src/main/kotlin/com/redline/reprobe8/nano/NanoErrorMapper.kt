package com.redline.reprobe8.nano

object NanoErrorMapper {

    fun retryDelaySeconds(retryDelayMs: Long?): Long? =
        retryDelayMs?.takeIf { it > 0L }?.let { (it + 999L) / 1000L }

    fun userMessage(error: Throwable): String {
        val nano = error as? NanoException
        val retry = nano?.let { retryDelaySeconds(it.retryDelayMs) }
        return when (nano?.code) {
            NanoErrorCodes.BUSY -> buildString {
                append("Gemini Nano is busy")
                if (retry != null) append(" — retry in ${retry}s")
                append(".")
            }

            NanoErrorCodes.BATTERY_QUOTA -> buildString {
                append("Gemini Nano battery quota exceeded; switch to Local server in Settings or try again later")
                if (retry != null) append(" (retry in ${retry}s)")
                append(".")
            }

            NanoErrorCodes.BACKGROUND_BLOCKED ->
                "Gemini Nano only runs while RE Probe 8 is in the foreground."

            else -> "Gemini Nano failed: ${error.message ?: error::class.simpleName}"
        }
    }
}
