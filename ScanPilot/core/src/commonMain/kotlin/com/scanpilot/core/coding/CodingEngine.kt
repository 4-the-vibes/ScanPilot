package com.scanpilot.core.coding

import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.profile.CodingFeature
import com.scanpilot.core.profile.CodingOption
import com.scanpilot.core.profile.ModuleDef
import com.scanpilot.core.profile.VehicleAction
import com.scanpilot.core.uds.UdsClient
import com.scanpilot.core.util.Hex
import com.scanpilot.core.util.u
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A saved copy of a module's data before we changed it. Stored one JSON object per line. */
data class CodingBackup(
    val timestamp: Long,
    val vin: String?,
    val profileId: String,
    val featureId: String,
    val featureName: String,
    val moduleId: String,
    val moduleTx: String,
    val readRequest: String,
    val writePrefix: String,
    val session: Int?,
    val original: String,
) {
    fun toJsonLine(): String = buildJsonObject {
        put("timestamp", timestamp); put("vin", vin); put("profileId", profileId); put("featureId", featureId)
        put("featureName", featureName); put("moduleId", moduleId); put("moduleTx", moduleTx)
        put("readRequest", readRequest); put("writePrefix", writePrefix); put("session", session); put("original", original)
    }.toString()

    companion object {
        fun fromJsonLine(line: String): CodingBackup? = try {
            val o = Json.parseToJsonElement(line).jsonObject
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            CodingBackup(
                o["timestamp"]!!.jsonPrimitive.content.toLong(), s("vin"), s("profileId")!!, s("featureId")!!,
                s("featureName") ?: s("featureId")!!, s("moduleId")!!, s("moduleTx") ?: "", s("readRequest")!!, s("writePrefix")!!,
                (o["session"] as? JsonPrimitive)?.content?.toIntOrNull(), s("original")!!,
            )
        } catch (_: Exception) { null }
    }
}

interface BackupStore {
    suspend fun append(backup: CodingBackup)
    suspend fun all(): List<CodingBackup>
}

data class FeatureValue(val raw: ByteArray, val bits: Int, val option: CodingOption?)

data class WriteResult(val before: FeatureValue, val after: FeatureValue, val verified: Boolean)

/**
 * Reads and changes coded settings and runs short actions, always through [WriteGuard],
 * always taking a backup first and always reading back to verify.
 */
class CodingEngine(
    private val elm: Elm327,
    private val backups: BackupStore,
    private val vehicleState: suspend () -> VehicleState,
    private val clock: () -> Long,
) {
    private fun client(m: ModuleDef) = UdsClient(elm, m.target)

    private fun responseSkip(readRequest: ByteArray) = readRequest.size // positive reply echoes the identifier

    suspend fun read(feature: CodingFeature, module: ModuleDef): FeatureValue {
        val uds = client(module)
        feature.session?.let { uds.session(it) }
        try {
            val req = Hex.decode(feature.readRequest)
            val r = uds.request(req, 500)
            val data = r.copyOfRange(responseSkip(req), r.size)
            return decode(feature, data)
        } finally {
            if (feature.session != null) withContext(NonCancellable) { runCatching { uds.session(0x01) } }
        }
    }

    private fun decode(feature: CodingFeature, data: ByteArray): FeatureValue {
        if (feature.byteIndex >= data.size) throw IllegalStateException("Module returned ${data.size} bytes; feature expects byte ${feature.byteIndex}")
        val bits = data.u(feature.byteIndex) and feature.mask
        return FeatureValue(data, bits, feature.options.firstOrNull { (it.value and feature.mask) == bits })
    }

    suspend fun write(
        feature: CodingFeature,
        module: ModuleDef,
        option: CodingOption,
        profileId: String,
        vin: String?,
    ): WriteResult {
        WriteGuard.checkModule(module)
        WriteGuard.checkState(vehicleState(), requireEngineOff = true)

        val uds = client(module)
        val readReq = Hex.decode(feature.readRequest)
        feature.session?.let { uds.session(it) }
        try {
            val r = uds.request(readReq, 500)
            val original = r.copyOfRange(responseSkip(readReq), r.size)
            val before = decode(feature, original)

            val updated = original.copyOf()
            val b = feature.byteIndex
            updated[b] = ((original.u(b) and feature.mask.inv()) or (option.value and feature.mask)).toByte()
            if (updated.contentEquals(original)) return WriteResult(before, before, true)

            val writeReq = Hex.decode(feature.writePrefix) + updated
            WriteGuard.checkRequest(writeReq)

            backups.append(
                CodingBackup(clock(), vin, profileId, feature.id, feature.name, module.id, module.target.tx,
                    feature.readRequest, feature.writePrefix, feature.session, Hex.encode(original, ""))
            )
            uds.request(writeReq, 1000)
            delay(150)
            val check = uds.request(readReq, 500)
            val after = decode(feature, check.copyOfRange(responseSkip(readReq), check.size))
            return WriteResult(before, after, after.raw.contentEquals(updated))
        } finally {
            if (feature.session != null) withContext(NonCancellable) { runCatching { uds.session(0x01) } }
        }
    }

    /** Writes the original bytes from a backup back to the module. */
    suspend fun restore(backup: CodingBackup, module: ModuleDef): Boolean {
        WriteGuard.checkModule(module)
        WriteGuard.checkState(vehicleState(), requireEngineOff = true)
        val uds = client(module)
        backup.session?.let { uds.session(it) }
        try {
            val writeReq = Hex.decode(backup.writePrefix) + Hex.decode(backup.original)
            WriteGuard.checkRequest(writeReq)
            uds.request(writeReq, 1000)
            delay(150)
            val readReq = Hex.decode(backup.readRequest)
            val r = uds.request(readReq, 500)
            return r.copyOfRange(readReq.size, r.size).contentEquals(Hex.decode(backup.original))
        } finally {
            if (backup.session != null) withContext(NonCancellable) { runCatching { uds.session(0x01) } }
        }
    }

    /**
     * Runs an action's steps. [VehicleAction.restore] steps and a return to the default session always run,
     * even after errors or cancellation, so actuators are never left under tester control.
     */
    suspend fun run(action: VehicleAction, module: ModuleDef, progress: (String) -> Unit = {}): List<String> {
        WriteGuard.checkModule(module)
        WriteGuard.checkState(vehicleState(), requireEngineOff = false)
        (action.steps + action.restore).forEach { s -> s.send?.let { WriteGuard.checkRequest(Hex.decode(it)) } }

        val uds = client(module)
        val log = ArrayList<String>()
        fun note(s: String) { log += s; progress(s) }
        try {
            action.session?.let { uds.session(it); note("Session ${Hex.byte(it)} opened") }
            for (step in action.steps) {
                step.send?.let { hex ->
                    try {
                        val r = uds.request(Hex.decode(hex), 1000)
                        note("$hex → ${Hex.encode(r)}")
                    } catch (e: Exception) {
                        if (step.expectPositive) throw e
                        note("$hex → ${e.message}")
                    }
                }
                if (step.delayMs > 0) delay(step.delayMs)
            }
        } finally {
            withContext(NonCancellable) {
                for (step in action.restore) {
                    step.send?.let { hex -> runCatching { uds.request(Hex.decode(hex), 1000) }.onSuccess { note("restore $hex OK") } }
                    if (step.delayMs > 0) delay(step.delayMs)
                }
                if (action.session != null) runCatching { uds.session(0x01) }
            }
        }
        return log
    }

    /** UDS/KWP clear DTCs in one module. Allowed on any module (doesn't change behaviour) but only when stopped. */
    suspend fun clearModuleDtcs(module: ModuleDef) {
        WriteGuard.checkState(vehicleState(), requireEngineOff = false)
        client(module).clearDtcs()
    }
}
