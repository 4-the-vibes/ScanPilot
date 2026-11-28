package com.scanpilot.app

import com.scanpilot.core.live.LogSink
import com.scanpilot.core.transport.ObdTransport

enum class DeviceKind { BLUETOOTH, SERIAL, WIFI, DEMO }

data class DeviceInfo(val id: String, val name: String, val kind: DeviceKind, val detail: String = "")

/** Everything the shared app needs from Android / Windows. */
interface Platform {
    val name: String
    val isMobile: Boolean

    /** Paired Bluetooth adapters (Android) or COM ports (Windows). Demo and Wi-Fi are added by the app. */
    suspend fun listDevices(): List<DeviceInfo>
    /** Bluetooth/serial transport, or for [DeviceKind.WIFI] a TCP transport to detail = "host:port". */
    fun createTransport(device: DeviceInfo): ObdTransport

    /** Requests runtime permissions (Android 12+ Bluetooth). Returns true when granted. */
    suspend fun ensurePermissions(): Boolean

    // App-private storage (settings, backups, user definitions)
    fun readText(name: String): String?
    fun writeText(name: String, text: String)
    fun appendText(name: String, text: String)

    /** Opens a CSV log in a user-visible location. */
    fun openCsv(baseName: String): Pair<LogSink, String>

    /** Lets the user send/save an exported file (share sheet on Android, folder path on Windows). */
    fun shareFile(path: String)

    fun keepScreenOn(on: Boolean)
    fun now(): Long
}
