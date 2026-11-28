package com.scanpilot.app

import com.scanpilot.core.elm.ElmProtocol

data class Settings(
    val imperial: Boolean = false,
    val advancedMode: Boolean = false,
    val protocol: ElmProtocol = ElmProtocol.AUTO,
    val wifiHost: String = "192.168.0.10",
    val wifiPort: Int = 35000,
    val lastDeviceId: String? = null,
    val dashboard: List<String> = listOf("010C", "010D", "0105", "0104", "0111", "0142"),
    val profileOverride: String? = null,
) {
    fun serialize(): String = buildString {
        appendLine("imperial=$imperial")
        appendLine("advancedMode=$advancedMode")
        appendLine("protocol=${protocol.code}")
        appendLine("wifiHost=$wifiHost")
        appendLine("wifiPort=$wifiPort")
        lastDeviceId?.let { appendLine("lastDeviceId=$it") }
        appendLine("dashboard=${dashboard.joinToString(",")}")
        profileOverride?.let { appendLine("profileOverride=$it") }
    }

    companion object {
        fun parse(text: String?): Settings {
            if (text == null) return Settings()
            val m = text.lines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
            val d = Settings()
            return Settings(
                imperial = m["imperial"]?.toBoolean() ?: d.imperial,
                advancedMode = m["advancedMode"]?.toBoolean() ?: d.advancedMode,
                protocol = m["protocol"]?.firstOrNull()?.let { ElmProtocol.fromCode(it) }?.takeIf { it != ElmProtocol.UNKNOWN } ?: d.protocol,
                wifiHost = m["wifiHost"] ?: d.wifiHost,
                wifiPort = m["wifiPort"]?.toIntOrNull() ?: d.wifiPort,
                lastDeviceId = m["lastDeviceId"],
                dashboard = m["dashboard"]?.split(',')?.filter { it.isNotBlank() } ?: d.dashboard,
                profileOverride = m["profileOverride"],
            )
        }
    }
}

/** Display conversion. Core values are always metric. */
object Units {
    data class Shown(val value: Double, val unit: String)

    fun show(v: Double, unit: String, imperial: Boolean): Shown {
        if (!imperial) return Shown(v, unit)
        return when (unit) {
            "°C" -> Shown(v * 9 / 5 + 32, "°F")
            "km/h" -> Shown(v * 0.621371, "mph")
            "km" -> Shown(v * 0.621371, "mi")
            "kPa" -> Shown(v * 0.145038, "psi")
            "L/h" -> Shown(v * 0.264172, "gal/h")
            "L" -> Shown(v * 0.264172, "gal")
            "L/100km" -> Shown(if (v > 0) 235.215 / v else 0.0, "mpg")
            "Nm" -> Shown(v * 0.737562, "lb·ft")
            else -> Shown(v, unit)
        }
    }

    fun range(min: Double, max: Double, unit: String, imperial: Boolean): Pair<Double, Double> {
        if (unit == "L/100km" && imperial) return 0.0 to 60.0
        return show(min, unit, imperial).value to show(max, unit, imperial).value
    }
}
