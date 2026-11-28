package com.scanpilot.core.obd

import com.scanpilot.core.formula.Formula

/** A standard SAE J1979 mode 01 / 02 parameter. Values are always metric. */
class PidDef(
    val pid: Int,
    val name: String,
    val shortName: String,
    val unit: String,
    val bytes: Int,
    val min: Double,
    val max: Double,
    formula: String,
    val category: String = "Engine",
) {
    val formula: Formula = Formula.parse(formula)
    val id: String get() = "01" + pid.toString(16).uppercase().padStart(2, '0')
    fun decode(data: ByteArray): Double = formula.eval(data)
}

object PidRegistry {
    private val list = listOf(
        PidDef(0x04, "Calculated engine load", "Load", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x05, "Engine coolant temperature", "Coolant", "°C", 1, -40.0, 130.0, "A-40"),
        PidDef(0x06, "Short term fuel trim — Bank 1", "STFT B1", "%", 1, -25.0, 25.0, "A*100/128-100", "Fuel"),
        PidDef(0x07, "Long term fuel trim — Bank 1", "LTFT B1", "%", 1, -25.0, 25.0, "A*100/128-100", "Fuel"),
        PidDef(0x08, "Short term fuel trim — Bank 2", "STFT B2", "%", 1, -25.0, 25.0, "A*100/128-100", "Fuel"),
        PidDef(0x09, "Long term fuel trim — Bank 2", "LTFT B2", "%", 1, -25.0, 25.0, "A*100/128-100", "Fuel"),
        PidDef(0x0A, "Fuel pressure (gauge)", "Fuel P", "kPa", 1, 0.0, 765.0, "A*3", "Fuel"),
        PidDef(0x0B, "Intake manifold absolute pressure", "MAP", "kPa", 1, 0.0, 255.0, "A"),
        PidDef(0x0C, "Engine RPM", "RPM", "rpm", 2, 0.0, 8000.0, "(A*256+B)/4"),
        PidDef(0x0D, "Vehicle speed", "Speed", "km/h", 1, 0.0, 220.0, "A"),
        PidDef(0x0E, "Timing advance", "Timing", "°", 1, -20.0, 60.0, "A/2-64"),
        PidDef(0x0F, "Intake air temperature", "IAT", "°C", 1, -40.0, 80.0, "A-40"),
        PidDef(0x10, "Mass air flow rate", "MAF", "g/s", 2, 0.0, 300.0, "(A*256+B)/100"),
        PidDef(0x11, "Throttle position", "Throttle", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x14, "O2 sensor B1S1 voltage", "O2 B1S1", "V", 2, 0.0, 1.275, "A/200", "O2"),
        PidDef(0x15, "O2 sensor B1S2 voltage", "O2 B1S2", "V", 2, 0.0, 1.275, "A/200", "O2"),
        PidDef(0x16, "O2 sensor B1S3 voltage", "O2 B1S3", "V", 2, 0.0, 1.275, "A/200", "O2"),
        PidDef(0x17, "O2 sensor B1S4 voltage", "O2 B1S4", "V", 2, 0.0, 1.275, "A/200", "O2"),
        PidDef(0x18, "O2 sensor B2S1 voltage", "O2 B2S1", "V", 2, 0.0, 1.275, "A/200", "O2"),
        PidDef(0x19, "O2 sensor B2S2 voltage", "O2 B2S2", "V", 2, 0.0, 1.275, "A/200", "O2"),
        PidDef(0x1F, "Run time since engine start", "Run time", "s", 2, 0.0, 65535.0, "A*256+B"),
        PidDef(0x21, "Distance traveled with MIL on", "MIL dist", "km", 2, 0.0, 65535.0, "A*256+B", "Status"),
        PidDef(0x22, "Fuel rail pressure (rel. manifold)", "Rail P", "kPa", 2, 0.0, 5177.0, "(A*256+B)*0.079", "Fuel"),
        PidDef(0x23, "Fuel rail gauge pressure", "Rail GP", "kPa", 2, 0.0, 655350.0, "(A*256+B)*10", "Fuel"),
        PidDef(0x24, "O2 sensor 1 equivalence ratio (wide band)", "λ S1", "λ", 4, 0.0, 2.0, "(A*256+B)*2/65536", "O2"),
        PidDef(0x2C, "Commanded EGR", "EGR cmd", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x2E, "Commanded evaporative purge", "Purge", "%", 1, 0.0, 100.0, "A*100/255", "Fuel"),
        PidDef(0x2F, "Fuel tank level", "Fuel level", "%", 1, 0.0, 100.0, "A*100/255", "Fuel"),
        PidDef(0x30, "Warm-ups since codes cleared", "Warm-ups", "", 1, 0.0, 255.0, "A", "Status"),
        PidDef(0x31, "Distance since codes cleared", "Dist clr", "km", 2, 0.0, 65535.0, "A*256+B", "Status"),
        PidDef(0x33, "Barometric pressure", "Baro", "kPa", 1, 0.0, 255.0, "A"),
        PidDef(0x34, "O2 sensor 1 wide band current", "O2 S1 I", "mA", 4, -128.0, 128.0, "(C*256+D)/256-128", "O2"),
        PidDef(0x3C, "Catalyst temperature B1S1", "Cat B1S1", "°C", 2, -40.0, 1000.0, "(A*256+B)/10-40"),
        PidDef(0x3D, "Catalyst temperature B2S1", "Cat B2S1", "°C", 2, -40.0, 1000.0, "(A*256+B)/10-40"),
        PidDef(0x42, "Control module voltage", "Voltage", "V", 2, 0.0, 16.0, "(A*256+B)/1000", "Electrical"),
        PidDef(0x43, "Absolute load value", "Abs load", "%", 2, 0.0, 200.0, "(A*256+B)*100/255"),
        PidDef(0x44, "Commanded air-fuel equivalence ratio", "λ cmd", "λ", 2, 0.0, 2.0, "(A*256+B)*2/65536", "Fuel"),
        PidDef(0x45, "Relative throttle position", "Rel thr", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x46, "Ambient air temperature", "Ambient", "°C", 1, -40.0, 60.0, "A-40"),
        PidDef(0x47, "Absolute throttle position B", "Thr B", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x49, "Accelerator pedal position D", "Pedal D", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x4A, "Accelerator pedal position E", "Pedal E", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x4C, "Commanded throttle actuator", "Thr cmd", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x4D, "Time run with MIL on", "MIL time", "min", 2, 0.0, 65535.0, "A*256+B", "Status"),
        PidDef(0x4E, "Time since codes cleared", "Clr time", "min", 2, 0.0, 65535.0, "A*256+B", "Status"),
        PidDef(0x51, "Fuel type", "Fuel type", "", 1, 0.0, 255.0, "A", "Status"),
        PidDef(0x52, "Ethanol fuel %", "Ethanol", "%", 1, 0.0, 100.0, "A*100/255", "Fuel"),
        PidDef(0x59, "Fuel rail absolute pressure", "Rail AP", "kPa", 2, 0.0, 655350.0, "(A*256+B)*10", "Fuel"),
        PidDef(0x5A, "Relative accelerator pedal position", "Pedal rel", "%", 1, 0.0, 100.0, "A*100/255"),
        PidDef(0x5B, "Hybrid battery pack remaining life", "HV SOC", "%", 1, 0.0, 100.0, "A*100/255", "Electrical"),
        PidDef(0x5C, "Engine oil temperature", "Oil temp", "°C", 1, -40.0, 150.0, "A-40"),
        PidDef(0x5E, "Engine fuel rate", "Fuel rate", "L/h", 2, 0.0, 100.0, "(A*256+B)/20", "Fuel"),
        PidDef(0x61, "Driver's demand engine torque", "Torque dmd", "%", 1, -125.0, 130.0, "A-125"),
        PidDef(0x62, "Actual engine torque", "Torque", "%", 1, -125.0, 130.0, "A-125"),
        PidDef(0x63, "Engine reference torque", "Ref torque", "Nm", 2, 0.0, 65535.0, "A*256+B"),
        PidDef(0xA6, "Odometer", "Odometer", "km", 4, 0.0, 999999.0, "(A*16777216+B*65536+C*256+D)/10", "Status"),
    )

    val all: List<PidDef> = list
    private val byPid = list.associateBy { it.pid }

    operator fun get(pid: Int): PidDef? = byPid[pid]

    /** Data length for PIDs we don't have a formula for — needed to walk multi-PID responses. */
    fun dataLength(pid: Int): Int? = byPid[pid]?.bytes ?: when (pid) {
        0x00, 0x20, 0x40, 0x60, 0x80, 0xA0, 0xC0 -> 4
        0x01, 0x41 -> 4
        0x02 -> 2
        0x03 -> 2
        0x12, 0x13, 0x1C, 0x1D, 0x1E -> 1
        else -> null
    }

    /** Recommended default dashboard. */
    val defaultDashboard = listOf(0x0C, 0x0D, 0x05, 0x04, 0x11, 0x42)
}
