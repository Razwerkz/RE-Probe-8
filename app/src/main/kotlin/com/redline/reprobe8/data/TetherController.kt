package com.redline.reprobe8.data

import com.redline.reprobe8.tether.TetherServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

suspend fun toggleTetherOnIo(
    controller: TetherController,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): TetherController.State = withContext(dispatcher) { controller.toggle() }

class TetherController(private val server: TetherServer) {
    data class State(
        val running: Boolean,
        val error: String?,
    )

    private val lock = Any()

    @Volatile
    var state: State = State(running = server.isRunning, error = null)
        private set

    fun refresh(): State = synchronized(lock) {
        state = State(
            running = server.isRunning,
            error = if (server.isRunning) null else state.error,
        )
        state
    }

    fun toggle(): State = synchronized(lock) {
        if (server.isRunning) {
            server.stop()
            state = State(running = false, error = null)
        } else {
            val started = server.start()
            state = if (started && server.isRunning) {
                State(running = true, error = null)
            } else {
                State(
                    running = false,
                    error = "Could not start PC tethering: port ${server.boundPort} is unavailable or already in use.",
                )
            }
        }
        state
    }
}
