package com.redline.reprobe8.data

import com.redline.reprobe8.tether.TetherServer
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TetherControllerTest {

    @Test
    fun `toggle starts and stops the loopback server and reports state`() {
        val server = TetherServer(port = 0, snapshotProvider = { "{}" })
        val controller = TetherController(server)
        try {
            val started = controller.toggle()
            assertTrue(started.running)
            assertNull(started.error)
            assertTrue(server.isRunning)

            val stopped = controller.toggle()
            assertFalse(stopped.running)
            assertNull(stopped.error)
            assertFalse(server.isRunning)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `toggle reports an error when the port is occupied`() {
        val blocker = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        try {
            val port = blocker.localPort
            val server = TetherServer(port = port, snapshotProvider = { "{}" })
            val controller = TetherController(server)
            val result = controller.toggle()
            assertFalse(result.running)
            assertNotNull(result.error)
            assertTrue(result.error!!.contains(port.toString()))
            server.stop()
        } finally {
            blocker.close()
        }
    }

    @Test
    fun `toggle off main thread dispatches onto the provided dispatcher`() = runBlocking {
        val server = TetherServer(port = 0, snapshotProvider = { "{}" })
        val controller = TetherController(server)
        val dispatcher = CountingDispatcher()
        try {
            val state = toggleTetherOnIo(controller, dispatcher)
            assertTrue("toggle must be dispatched through the supplied IO dispatcher", dispatcher.dispatched)
            assertTrue(state.running)
            assertTrue(server.isRunning)
        } finally {
            server.stop()
        }
    }

    private class CountingDispatcher : CoroutineDispatcher() {
        var dispatched = false

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatched = true
            block.run()
        }
    }
}
