package com.redline.reprobe8.nano

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MlKitCallbackFlowTest {

    @Test
    fun `callback stream keeps all text and thought chunks with a slow collector`() = runTest {
        val events = callbackEventFlow { onText, onThought, _ ->
            repeat(200) { index -> onText("t$index") }
            onThought("thought")
            emptyList()
        }.onEach { delay(1) }.toList()

        val texts = events.filterIsInstance<NanoStreamEvent.TextDelta>().map { it.text }
        assertEquals((0 until 200).map { "t$it" }, texts)
        assertEquals(
            listOf(NanoStreamEvent.ThoughtDelta("thought")),
            events.filterIsInstance<NanoStreamEvent.ThoughtDelta>(),
        )
    }
}
