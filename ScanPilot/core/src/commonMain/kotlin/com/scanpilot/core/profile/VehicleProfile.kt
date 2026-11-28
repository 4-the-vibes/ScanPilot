package com.scanpilot.core.profile

import com.scanpilot.core.elm.EcuTarget
import com.scanpilot.core.elm.ElmProtocol
import com.scanpilot.core.formula.Formula
import com.scanpilot.core.util.Hex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * What kind of system a module controls. This drives the write safety policy:
 * only BODY, COMFORT and INFOTAINMENT modules can ever be written to (see WriteGuard).
 */
enum class ModuleCategory(val writable: Boolean, val label: String) {
    POWERTRAIN(false, "Powertrain"),
    CHASSIS(false, "Chassis (brakes/steering/ADAS)"),
    SAFETY(false, "Safety (airbag/immobiliser)"),
    GATEWAY(false, "Gateway"),
    BODY(true, "Body"),
    COMFORT(true, "Comfort"),
    INFOTAINMENT(true, "Infotainment/cluster"),
    UNKNOWN(false, "Unknown");

    companion object {
        fun parse(s: String?): ModuleCategory = entries.firstOrNull { it.name.equals(s, true) } ?: UNKNOWN
    }
}

/** How trustworthy a definition is. EXPERIMENTAL entries are hidden unless advanced mode is on. */
enum class Confidence(val label: String) {
    STANDARD("ISO/SAE standard"),
    VERIFIED("Verified on a vehicle"),
    COMMUNITY("Community sourced — verify"),
    EXPERIMENTAL("Experimental");

    companion object {
        fun parse(s: String?): Confidence = entries.firstOrNull { it.name.equals(s, true) } ?: EXPERIMENTAL
    }
}

data class ModuleDef(
    val id: String,
    val name: String,
    val target: EcuTarget,
    val category: ModuleCategory,
    /** "uds" (19/22/2E/14) or "kwp" (18/21/3B/14). */
    val dialect: String,
    val confidence: Confidence,
    val notes: String?,
)

data class ExtendedPid(
    val id: String,
    val name: String,
    val moduleId: String,
    /** Full request, e.g. "221E00" or "2101". */
    val request: String,
    val formula: Formula,
    val unit: String,
    val min: Double,
    val max: Double,
    val confidence: Confidence,
) {
    val requestBytes: ByteArray get() = Hex.decode(request)
}

data class CodingOption(val label: String, val value: Int)

/**
 * A setting stored as some bits of a data identifier in a body/comfort module.
 * Read with [readRequest], change bits under [mask] at [byteIndex], write back with [writePrefix] + full data.
 */
data class CodingFeature(
    val id: String,
    val name: String,
    val description: String,
    val moduleId: String,
    val readRequest: String,
    val writePrefix: String,
    val session: Int?,
    val byteIndex: Int,
    val mask: Int,
    val options: List<CodingOption>,
    val confidence: Confidence,
    val source: String?,
)

data class ActionStep(
    val send: String?,
    val expectPositive: Boolean,
    val delayMs: Long,
)

/**
 * A short command sequence such as an actuator test (door lock/unlock) or a body service routine.
 * [restore] always runs afterwards, even if a step fails or the user cancels — use it to hand control back
 * to the module (2F xx xx 00 returnControlToECU) and leave the extended session.
 */
data class VehicleAction(
    val id: String,
    val name: String,
    val description: String,
    val moduleId: String,
    val group: String,
    val session: Int?,
    val steps: List<ActionStep>,
    val restore: List<ActionStep>,
    val confidence: Confidence,
    val warning: String?,
    val source: String?,
)

data class ProfileNote(val title: String, val text: String)

data class VehicleProfile(
    val id: String,
    val make: String,
    val name: String,
    val description: String,
    /** VIN world manufacturer identifiers (first 3 chars) this profile applies to. Empty = any vehicle. */
    val wmi: List<String>,
    val modules: List<ModuleDef>,
    val pids: List<ExtendedPid>,
    val features: List<CodingFeature>,
    val actions: List<VehicleAction>,
    val notes: List<ProfileNote>,
    val dtcDescriptions: Map<String, String>,
) {
    fun module(id: String): ModuleDef? = modules.firstOrNull { it.id == id }

    fun matchesVin(vin: String?): Boolean =
        wmi.isEmpty() || (vin != null && wmi.any { vin.uppercase().startsWith(it.uppercase()) })

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun parse(text: String): VehicleProfile = fromJson(json.parseToJsonElement(text).jsonObject)

        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        private fun JsonObject.req(k: String): String = str(k) ?: throw ProfileException("Missing \"$k\"")
        private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.let { p ->
            p.intOrNull ?: p.content.let { c -> if (c.startsWith("0x", true)) c.substring(2).toIntOrNull(16) else c.toIntOrNull(16) }
        }
        private fun JsonObject.dbl(k: String): Double? = (this[k] as? JsonPrimitive)?.content?.toDoubleOrNull()
        private fun JsonObject.arr(k: String): List<JsonElement> = (this[k] as? JsonArray) ?: emptyList()
        private fun hex(s: String): String = Hex.encode(Hex.decode(s), "") // validate + normalise

        private fun steps(list: List<JsonElement>): List<ActionStep> = list.map { e ->
            val o = e.jsonObject
            ActionStep(
                send = o.str("send")?.let(::hex),
                expectPositive = (o["expectPositive"] as? JsonPrimitive)?.booleanOrNull ?: true,
                delayMs = (o["delayMs"] as? JsonPrimitive)?.longOrNull ?: 0L,
            )
        }

        fun fromJson(o: JsonObject): VehicleProfile {
            val modules = o.arr("modules").map { e ->
                val m = e.jsonObject
                val tx = m.req("tx").uppercase()
                val rx = m.str("rx")?.uppercase()
                val ext = m.int("extAddr")
                val proto = m.str("protocol")?.let { ElmProtocol.fromCode(it.first()) }
                ModuleDef(
                    id = m.req("id"),
                    name = m.req("name"),
                    target = if (rx != null) EcuTarget(tx, rx, ext, proto) else EcuTarget.fromTx(tx, ext, proto),
                    category = ModuleCategory.parse(m.str("category")),
                    dialect = m.str("dialect") ?: "uds",
                    confidence = Confidence.parse(m.str("confidence")),
                    notes = m.str("notes"),
                )
            }
            val ids = modules.map { it.id }.toSet()
            fun checkModule(id: String, what: String) { if (id !in ids) throw ProfileException("$what refers to unknown module '$id'") }

            val pids = o.arr("pids").map { e ->
                val p = e.jsonObject
                val mod = p.req("module"); checkModule(mod, "PID ${p.str("id")}")
                ExtendedPid(
                    id = p.req("id"), name = p.req("name"), moduleId = mod,
                    request = hex(p.req("request")),
                    formula = Formula.parse(p.req("formula")),
                    unit = p.str("unit") ?: "",
                    min = p.dbl("min") ?: 0.0, max = p.dbl("max") ?: 100.0,
                    confidence = Confidence.parse(p.str("confidence")),
                )
            }
            val features = o.arr("features").map { e ->
                val f = e.jsonObject
                val mod = f.req("module"); checkModule(mod, "Feature ${f.str("id")}")
                CodingFeature(
                    id = f.req("id"), name = f.req("name"), description = f.str("description") ?: "",
                    moduleId = mod,
                    readRequest = hex(f.req("read")),
                    writePrefix = hex(f.req("writePrefix")),
                    session = f.int("session"),
                    byteIndex = (f["byte"] as? JsonPrimitive)?.intOrNull ?: 0,
                    mask = f.int("mask") ?: 0xFF,
                    options = f.arr("options").map { oe ->
                        val oo = oe.jsonObject
                        CodingOption(oo.req("label"), oo.int("value") ?: throw ProfileException("option needs value"))
                    },
                    confidence = Confidence.parse(f.str("confidence")),
                    source = f.str("source"),
                )
            }
            val actions = o.arr("actions").map { e ->
                val a = e.jsonObject
                val mod = a.req("module"); checkModule(mod, "Action ${a.str("id")}")
                VehicleAction(
                    id = a.req("id"), name = a.req("name"), description = a.str("description") ?: "",
                    moduleId = mod, group = a.str("group") ?: "Actions",
                    session = a.int("session"),
                    steps = steps(a.arr("steps")),
                    restore = steps(a.arr("restore")),
                    confidence = Confidence.parse(a.str("confidence")),
                    warning = a.str("warning"), source = a.str("source"),
                )
            }
            val notes = o.arr("notes").map { e -> ProfileNote(e.jsonObject.req("title"), e.jsonObject.req("text")) }
            val dtcs = (o["dtcDescriptions"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.content } ?: emptyMap()
            return VehicleProfile(
                id = o.req("id"), make = o.str("make") ?: "Generic", name = o.req("name"),
                description = o.str("description") ?: "",
                wmi = o.arr("wmi").map { it.jsonPrimitive.content },
                modules = modules, pids = pids, features = features, actions = actions, notes = notes,
                dtcDescriptions = dtcs,
            )
        }
    }
}

class ProfileException(message: String) : Exception(message)
