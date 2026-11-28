package com.scanpilot.core.coding

import com.scanpilot.core.elm.EcuTarget
import com.scanpilot.core.profile.ModuleCategory
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.util.Hex
import com.scanpilot.core.util.u

class WriteBlockedException(reason: String) : Exception(reason)

data class VehicleState(val speedKmh: Double?, val rpm: Double?)

/**
 * The app's single safety gate for anything that changes state in a vehicle module.
 *
 * Policy (cannot be turned off from the UI or from profile files):
 *  1. Writes only go to modules categorised BODY / COMFORT / INFOTAINMENT. Engine, transmission, brakes, steering,
 *     ADAS, airbag, immobiliser and gateway modules are read-only. Well-known powertrain addresses are always
 *     treated as powertrain no matter what a profile says.
 *  2. Only these services may be sent: 2E (write DID), 3B (write local id), 2F (I/O control), 31 (routine),
 *     10 01/03 (default/extended session), 3E, 14 (clear DTCs). Never: programming session, ECU reset,
 *     security access, communication control, DTC-setting control, memory writes or flashing.
 *  3. Vehicle must be confirmed stationary (speed = 0 from the engine ECU). Coding writes also require the
 *     engine to be off (RPM = 0). If the state can't be read, the write is refused.
 */
object WriteGuard {

    private val ALLOWED_SERVICES = setOf(0x2E, 0x3B, 0x2F, 0x30, 0x31, 0x10, 0x3E, 0x14)
    private val ALLOWED_SESSIONS = setOf(0x01, 0x03, 0x81, 0x83)

    /** Addresses that are powertrain/chassis on essentially every vehicle. */
    fun isProtectedAddress(t: EcuTarget): Boolean {
        val tx = t.tx.uppercase()
        if (tx.length == 3) {
            val v = tx.toInt(16)
            return v in 0x7DF..0x7E7 // OBD functional + engine/transmission/hybrid physical ids
        }
        // 29-bit 18DA<target>F1: 0x00-0x1F are engine/transmission by J1979 convention.
        if (tx.startsWith("18DA") || tx.startsWith("18DB")) {
            val target = tx.substring(4, 6).toInt(16)
            return tx.startsWith("18DB") || target <= 0x1F
        }
        return false
    }

    fun effectiveCategory(m: ModuleDef): ModuleCategory =
        if (isProtectedAddress(m.target)) ModuleCategory.POWERTRAIN else m.category

    fun checkModule(m: ModuleDef) {
        val cat = effectiveCategory(m)
        if (!cat.writable) throw WriteBlockedException(
            "${m.name} is a ${cat.label} module. This app never writes to modules that affect how the vehicle drives, brakes, steers or protects occupants."
        )
    }

    fun checkRequest(request: ByteArray) {
        if (request.isEmpty()) throw WriteBlockedException("Empty request")
        val sid = request.u(0)
        if (sid !in ALLOWED_SERVICES) throw WriteBlockedException("Service ${Hex.byte(sid)} is not allowed by the safety policy")
        if (sid == 0x10 && (request.size < 2 || request.u(1) !in ALLOWED_SESSIONS))
            throw WriteBlockedException("Only default/extended diagnostic sessions are allowed")
        if (request.size > 7) throw WriteBlockedException("Request longer than one CAN frame — not supported for writes")
    }

    fun checkState(state: VehicleState, requireEngineOff: Boolean) {
        val speed = state.speedKmh ?: throw WriteBlockedException("Couldn't read vehicle speed — refusing to write. Turn ignition on and retry.")
        if (speed > 0.5) throw WriteBlockedException("Vehicle is moving (${speed.toInt()} km/h). Stop and put it in Park first.")
        if (requireEngineOff) {
            val rpm = state.rpm ?: throw WriteBlockedException("Couldn't read engine RPM — refusing to write.")
            if (rpm > 50) throw WriteBlockedException("Turn the engine off (ignition ON, engine OFF) before changing settings.")
        }
    }
}
