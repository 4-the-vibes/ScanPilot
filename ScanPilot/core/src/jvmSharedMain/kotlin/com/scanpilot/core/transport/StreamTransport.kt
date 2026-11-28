package com.scanpilot.core.transport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Base for byte-stream links (Bluetooth RFCOMM socket, serial port, TCP). A daemon thread pumps the
 * InputStream into [input], so blocking reads never block coroutines.
 */
abstract class StreamTransport : ObdTransport {
    private var channel = Channel<ByteArray>(Channel.UNLIMITED)
    override val input: ReceiveChannel<ByteArray> get() = channel

    @Volatile private var connected = false
    override val isConnected: Boolean get() = connected

    private var output: OutputStream? = null
    private var reader: Thread? = null

    /** Open the underlying link and return its streams. Called on Dispatchers.IO. */
    protected abstract fun openStreams(): Pair<InputStream, OutputStream>
    protected abstract fun closeLink()

    override suspend fun connect() = withContext(Dispatchers.IO) {
        channel = Channel(Channel.UNLIMITED)
        val (ins, outs) = try { openStreams() } catch (e: Exception) {
            throw TransportException("Couldn't connect to $displayName: ${e.message}", e)
        }
        output = outs
        connected = true
        reader = thread(isDaemon = true, name = "obd-reader") {
            val buf = ByteArray(1024)
            try {
                while (connected) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (n > 0) channel.trySend(buf.copyOf(n))
                }
            } catch (_: IOException) {
            } finally {
                connected = false
                channel.close(TransportException("Connection to $displayName lost"))
            }
        }
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        val o = output ?: throw TransportException("Not connected")
        try { o.write(data); o.flush() } catch (e: IOException) {
            connected = false
            throw TransportException("Write failed: ${e.message}", e)
        }
    }

    override suspend fun close() = withContext(Dispatchers.IO) {
        connected = false
        try { closeLink() } catch (_: Exception) {}
        channel.close()
        Unit
    }
}

/** Wi-Fi ELM327 dongles (usually 192.168.0.10:35000) — works on Android and Windows. */
class TcpTransport(private val host: String, private val port: Int) : StreamTransport() {
    override val displayName = "Wi-Fi $host:$port"
    private var socket: Socket? = null

    override fun openStreams(): Pair<InputStream, OutputStream> {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 5000)
        s.tcpNoDelay = true
        socket = s
        return s.getInputStream() to s.getOutputStream()
    }

    override fun closeLink() { socket?.close(); socket = null }
}
