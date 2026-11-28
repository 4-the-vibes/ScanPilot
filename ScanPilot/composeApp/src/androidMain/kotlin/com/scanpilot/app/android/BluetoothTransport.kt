package com.scanpilot.app.android

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.scanpilot.core.transport.StreamTransport
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Bluetooth Classic SPP (RFCOMM) link to an ELM327. Tries the standard secure socket, then insecure,
 * then the reflection "channel 1" fallback that many cheap clones need.
 */
@SuppressLint("MissingPermission")
class BluetoothTransport(
    private val adapter: BluetoothAdapter,
    private val device: BluetoothDevice,
) : StreamTransport() {

    override val displayName: String = device.name ?: device.address
    private var socket: BluetoothSocket? = null

    override fun openStreams(): Pair<InputStream, OutputStream> {
        adapter.cancelDiscovery() // discovery slows/breaks RFCOMM connects
        val attempts: List<() -> BluetoothSocket> = listOf(
            { device.createRfcommSocketToServiceRecord(SPP_UUID) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
            {
                val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(device, 1) as BluetoothSocket
            },
        )
        var last: Exception? = null
        for (create in attempts) {
            try {
                val s = create()
                s.connect()
                socket = s
                return s.inputStream to s.outputStream
            } catch (e: Exception) {
                last = e
                try { socket?.close() } catch (_: IOException) {}
                socket = null
                Thread.sleep(300)
            }
        }
        throw IOException("Bluetooth connect failed (${last?.message}). Is the adapter powered and paired, and not connected to another app?", last)
    }

    override fun closeLink() {
        socket?.close(); socket = null
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
