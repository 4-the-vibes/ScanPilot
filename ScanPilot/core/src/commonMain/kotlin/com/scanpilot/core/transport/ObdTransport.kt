package com.scanpilot.core.transport

import kotlinx.coroutines.channels.ReceiveChannel

/**
 * A byte pipe to an ELM327-compatible adapter. Implementations:
 *  - Android: Bluetooth Classic SPP (RFCOMM)
 *  - Desktop/Windows: serial COM port (Bluetooth SPP shows up as a COM port), TCP (Wi-Fi dongles)
 *  - Common: [com.scanpilot.core.sim.Elm327Simulator] for demo mode and tests
 *
 * The transport owns a reader loop and pushes everything it receives into [input].
 */
interface ObdTransport {
    val displayName: String
    val isConnected: Boolean

    /** Bytes received from the adapter, in order. Closed when the link drops. */
    val input: ReceiveChannel<ByteArray>

    suspend fun connect()
    suspend fun write(data: ByteArray)
    suspend fun close()
}

class TransportException(message: String, cause: Throwable? = null) : Exception(message, cause)
