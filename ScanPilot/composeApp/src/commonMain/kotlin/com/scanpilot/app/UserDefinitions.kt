package com.scanpilot.app

import com.scanpilot.core.profile.ModuleCategory
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.profile.VehicleProfile
import com.scanpilot.core.util.Hex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * "My definitions": a user-editable profile (JSON) that applies to every vehicle. Features discovered
 * with DID Explorer are saved here. Stored as user_definitions.json in app storage.
 */
class UserDefinitions(private val load: () -> String?, private val save: (String) -> Unit) {

    private val pretty = Json { prettyPrint = true }

    var json: JsonObject = parseOrEmpty(load())
        private set

    val profile: VehicleProfile get() = VehicleProfile.fromJson(json)

    val text: String get() = pretty.encodeToString(JsonObject.serializer(), json)

    /** Replace with hand-edited JSON. Throws if it doesn't parse as a profile. */
    fun replace(text: String) {
        val obj = Json.parseToJsonElement(text).jsonObject
        VehicleProfile.fromJson(obj) // validate
        json = obj
        persist()
    }

    private fun persist() = save(text)

    private fun arr(key: String): List<kotlinx.serialization.json.JsonElement> = (json[key] as? JsonArray) ?: emptyList()

    private fun withArray(key: String, items: List<kotlinx.serialization.json.JsonElement>) {
        json = JsonObject(json + (key to JsonArray(items)))
    }

    fun ensureModule(m: ModuleDef, category: ModuleCategory): String {
        val id = "u_" + m.target.tx.lowercase() + (m.target.extAddr?.let { "_" + Hex.byte(it).lowercase() } ?: "")
        val existing = arr("modules").filter { (it.jsonObject["id"] as? JsonPrimitive)?.content != id }
        val mod = buildJsonObject {
            put("id", id); put("name", m.name); put("tx", m.target.tx); put("rx", m.target.rx)
            m.target.extAddr?.let { put("extAddr", Hex.byte(it)) }
            put("dialect", m.dialect); put("category", category.name.lowercase()); put("confidence", "experimental")
        }
        withArray("modules", existing + mod)
        return id
    }

    fun addFeature(
        module: ModuleDef,
        category: ModuleCategory,
        name: String,
        readRequest: String,
        byteIndex: Int,
        mask: Int,
        options: List<Pair<String, Int>>,
    ) {
        val moduleId = ensureModule(module, category)
        val kwp = readRequest.startsWith("21")
        val writePrefix = if (kwp) "3B" + readRequest.substring(2) else "2E" + readRequest.substring(2)
        val id = "u_" + readRequest.lowercase() + "_" + byteIndex + "_" + Hex.byte(mask).lowercase()
        val f = buildJsonObject {
            put("id", id); put("name", name); put("description", "Saved from DID Explorer")
            put("module", moduleId); put("read", readRequest); put("writePrefix", writePrefix)
            if (!kwp) put("session", "03")
            put("byte", byteIndex); put("mask", Hex.byte(mask))
            put("options", buildJsonArray {
                options.forEach { (label, v) -> add(buildJsonObject { put("label", label); put("value", Hex.byte(v)) }) }
            })
            put("confidence", "experimental"); put("source", "My discovery")
        }
        withArray("features", arr("features").filter { (it.jsonObject["id"] as? JsonPrimitive)?.content != id } + f)
        persist()
    }

    companion object {
        val EMPTY = """
            {"id":"user","make":"Any","name":"My definitions","description":"Your own modules, features and actions. Applies to every vehicle.",
             "wmi":[],"modules":[],"pids":[],"features":[],"actions":[],"notes":[]}
        """.trimIndent()

        private fun parseOrEmpty(t: String?): JsonObject = try {
            val o = Json.parseToJsonElement(t ?: EMPTY).jsonObject
            VehicleProfile.fromJson(o); o
        } catch (_: Exception) { Json.parseToJsonElement(EMPTY).jsonObject }
    }
}
