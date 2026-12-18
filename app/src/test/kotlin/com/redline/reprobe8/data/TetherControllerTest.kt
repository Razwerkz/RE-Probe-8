package com.redline.reprobe8.data

import com.redline.reprobe8.tether.TetherServer
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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

    @Test
    fun `concurrent toggles stay serialized and match server state`() = runBlocking {
        val server = TetherServer(port = 0, snapshotProvider = { "{}" })
        val controller = TetherController(server)
        try {
            assertTrue(controller.toggle().running)
            repeat(20) {
                val silentClient = Socket("127.0.0.1", server.boundPort)
                try {
                    if (!server.isRunning) {
                        assertTrue(controller.toggle().running)
                    }
                    val threads = 4
                    val ready = CountDownLatch(threads)
                    val start = CountDownLatch(1)
                    val pool = Executors.newFixedThreadPool(threads)
                    try {
                        repeat(threads) {
                            pool.execute {
                                ready.countDown()
                                start.await()
                                controller.toggle()
                            }
                        }
                        ready.await()
                        start.countDown()
                        pool.shutdown()
                        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
                    } finally {
                        pool.shutdownNow()
                    }
                    assertEquals(
                        "controller state ${controller.state} must match server running=${server.isRunning}",
                        server.isRunning,
                        controller.state.running,
                    )
                } finally {
                    silentClient.close()
                }
            }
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
