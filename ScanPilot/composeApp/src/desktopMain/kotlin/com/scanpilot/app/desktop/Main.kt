package com.scanpilot.app.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.fazecast.jSerialComm.SerialPort
import com.scanpilot.app.AppController
import com.scanpilot.app.DeviceInfo
import com.scanpilot.app.DeviceKind
import com.scanpilot.app.Platform
import com.scanpilot.app.ui.App
import com.scanpilot.core.live.LogSink
import com.scanpilot.core.transport.ObdTransport
import com.scanpilot.core.transport.StreamTransport
import com.scanpilot.core.transport.TcpTransport
import java.awt.Desktop
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Windows 11 (and macOS/Linux) entry point — same UI and core as Android. */
fun main() {
  val controller = AppController(DesktopPlatform)
  application {
    Window(
        onCloseRequest = { controller.disconnect(); exitApplication() },
        title = "ScanPilot",
        state = rememberWindowState(width = 1200.dp, height = 820.dp),
    ) {
        App(controller, wide = true)
    }
  }
}

object DesktopPlatform : Platform {
    override val name = "Desktop"
    override val isMobile = false

    private val dataDir: File by lazy {
        val base = System.getenv("APPDATA")?.let { File(it) } ?: File(System.getProperty("user.home"), ".config")
        File(base, "ScanPilot").apply { mkdirs() }
    }
    private val logDir: File by lazy {
        File(System.getProperty("user.home"), "Documents/ScanPilot").apply { mkdirs() }
    }

    override suspend fun listDevices(): List<DeviceInfo> =
        SerialPort.getCommPorts().map { p ->
            DeviceInfo(p.systemPortName, "${p.systemPortName} – ${p.descriptivePortName}", DeviceKind.SERIAL, p.portDescription ?: "")
        }

    override fun createTransport(device: DeviceInfo): ObdTransport =
        if (device.kind == DeviceKind.WIFI) {
            TcpTransport(device.detail.substringBefore(':'), device.detail.substringAfter(':', "35000").toIntOrNull() ?: 35000)
        } else SerialTransport(device.id)

    override suspend fun ensurePermissions() = true

    override fun readText(name: String): String? = File(dataDir, name).takeIf { it.exists() }?.readText()
    override fun writeText(name: String, text: String) { File(dataDir, name).writeText(text) }
    override fun appendText(name: String, text: String) { File(dataDir, name).appendText(text) }

    override fun openCsv(baseName: String): Pair<LogSink, String> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val f = File(logDir, "${baseName}_$stamp.csv")
        val w = f.bufferedWriter()
        return object : LogSink {
            override fun header(columns: List<String>) { w.write((listOf("time_ms") + columns).joinToString(",") { "\"$it\"" }); w.newLine() }
            override fun row(timestamp: Long, values: List<String>) { w.write((listOf(timestamp.toString()) + values).joinToString(",")); w.newLine() }
            override fun close() { runCatching { w.flush(); w.close() } }
        } to f.absolutePath
    }

    override fun shareFile(path: String) {
        runCatching { Desktop.getDesktop().open(File(path).parentFile) }
    }

    override fun keepScreenOn(on: Boolean) = Unit
    override fun now(): Long = System.currentTimeMillis()
}

/**
 * Serial / USB / Bluetooth-SPP link on Windows. A paired Bluetooth ELM327 appears as an "Outgoing" COM port;
 * USB adapters (FTDI/CH340) appear as a COM port too. Baud rate is ignored for Bluetooth virtual ports.
 */
class SerialTransport(private val portName: String, private val baud: Int = 38400) : StreamTransport() {
    override val displayName = portName
    private var port: SerialPort? = null

    override fun openStreams(): Pair<InputStream, OutputStream> {
        val p = SerialPort.getCommPort(portName)
        p.setComPortParameters(baud, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
        p.setComPortTimeouts(SerialPort.TIMEOUT_READ_SEMI_BLOCKING, 0, 0)
        if (!p.openPort()) throw IllegalStateException("Couldn't open $portName (in use by another program?)")
        port = p
        return p.inputStream to p.outputStream
    }

    override fun closeLink() { port?.closePort(); port = null }
}
