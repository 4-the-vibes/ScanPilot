package com.scanpilot.app.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.scanpilot.app.DeviceInfo
import com.scanpilot.app.DeviceKind
import com.scanpilot.app.Platform
import com.scanpilot.core.live.LogSink
import com.scanpilot.core.transport.ObdTransport
import com.scanpilot.core.transport.TcpTransport
import com.scanpilot.core.transport.TransportException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AndroidPlatform(private val context: Context) : Platform {
    override val name = "Android"
    override val isMobile = true

    /** Set by MainActivity: launches the permission dialog and suspends until the user answers. */
    var permissionRequester: (suspend (Array<String>) -> Boolean)? = null
    var activity: MainActivity? = null

    private val btManager get() = context.getSystemService(BluetoothManager::class.java)

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else emptyArray()

    override suspend fun ensurePermissions(): Boolean {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return true
        return permissionRequester?.invoke(missing.toTypedArray()) ?: false
    }

    @SuppressLint("MissingPermission")
    override suspend fun listDevices(): List<DeviceInfo> {
        val adapter = btManager?.adapter ?: return emptyList()
        if (!adapter.isEnabled) throw TransportException("Bluetooth is off — turn it on to see paired adapters")
        return adapter.bondedDevices
            .sortedByDescending { looksLikeObd(it.name) }
            .filter { d -> d.bluetoothClass?.majorDeviceClass != BluetoothClass.Device.Major.AUDIO_VIDEO }
            .map { DeviceInfo(it.address, it.name ?: it.address, DeviceKind.BLUETOOTH, it.address) }
    }

    private fun looksLikeObd(name: String?): Boolean {
        val n = (name ?: "").uppercase()
        return listOf("OBD", "ELM", "V-LINK", "VLINK", "VGATE", "ICAR", "KONNWEI", "VEEPEAK", "OBDLINK", "CAN").any { n.contains(it) }
    }

    @SuppressLint("MissingPermission")
    override fun createTransport(device: DeviceInfo): ObdTransport {
        if (device.kind == DeviceKind.WIFI) return tcp(device.detail)
        val adapter = btManager?.adapter ?: throw TransportException("No Bluetooth on this device")
        return BluetoothTransport(adapter, adapter.getRemoteDevice(device.id))
    }

    private fun file(name: String) = File(context.filesDir, name)

    override fun readText(name: String): String? = file(name).takeIf { it.exists() }?.readText()
    override fun writeText(name: String, text: String) { file(name).writeText(text) }
    override fun appendText(name: String, text: String) { file(name).appendText(text) }

    override fun openCsv(baseName: String): Pair<LogSink, String> {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val f = File(dir, "${baseName}_$stamp.csv")
        return CsvSink(f) to f.absolutePath
    }

    override fun shareFile(path: String) {
        val f = File(path)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun keepScreenOn(on: Boolean) {
        val a = activity ?: return
        a.runOnUiThread {
            if (on) a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun now(): Long = System.currentTimeMillis()
}

/** CSV writer shared by Android and desktop (same code, kept per-platform to avoid another source set). */
class CsvSink(file: File) : LogSink {
    private val w = file.bufferedWriter()
    override fun header(columns: List<String>) { w.write((listOf("time_ms") + columns).joinToString(",") { "\"$it\"" }); w.newLine() }
    override fun row(timestamp: Long, values: List<String>) { w.write((listOf(timestamp.toString()) + values).joinToString(",")); w.newLine() }
    override fun close() { try { w.flush(); w.close() } catch (_: Exception) {} }
}

internal fun tcp(hostPort: String): TcpTransport {
    val host = hostPort.substringBefore(':').ifBlank { "192.168.0.10" }
    val port = hostPort.substringAfter(':', "35000").toIntOrNull() ?: 35000
    return TcpTransport(host, port)
}
