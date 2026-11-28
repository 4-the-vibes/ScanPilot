package com.scanpilot.core.uds

import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.elm.EcuTarget
import com.scanpilot.core.obd.Dtc
import com.scanpilot.core.obd.DtcKind
import com.scanpilot.core.util.Hex
import com.scanpilot.core.util.u

class UdsNegativeResponse(val service: Int, val nrc: Int) :
    Exception("Module rejected ${Hex.byte(service)}: ${Nrc.describe(nrc)} (NRC ${Hex.byte(nrc)})")

class UdsNoResponse(request: String, target: EcuTarget) : Exception("No response from ${target.label} to $request")

object Nrc {
    fun describe(nrc: Int): String = when (nrc) {
        0x10 -> "general reject"
        0x11 -> "service not supported"
        0x12 -> "sub-function not supported"
        0x13 -> "incorrect message length or format"
        0x14 -> "response too long"
        0x21 -> "busy, repeat request"
        0x22 -> "conditions not correct (engine running? wrong session? speed > 0?)"
        0x24 -> "request sequence error"
        0x25 -> "no response from sub-net component"
        0x26 -> "failure prevents execution"
        0x31 -> "request out of range (identifier not supported)"
        0x33 -> "security access denied (needs a seed/key unlock)"
        0x35 -> "invalid key"
        0x36 -> "exceeded number of attempts"
        0x37 -> "required time delay not expired"
        0x70 -> "upload/download not accepted"
        0x72 -> "general programming failure"
        0x78 -> "response pending"
        0x7E -> "sub-function not supported in active session"
        0x7F -> "service not supported in active session"
        0x81 -> "RPM too high"
        0x83 -> "engine is running"
        0x88 -> "vehicle speed too high"
        0x8F -> "brake switch not closed"
        0x90 -> "shifter not in park/neutral"
        0x93 -> "voltage too low"
        else -> "unknown reason"
    }
}

/**
 * ISO 14229 (UDS) and the KWP2000 services Toyota/Nissan body ECUs still use, addressed to one module.
 * All *write* services go through [WriteGuard] first.
 */
class UdsClient(private val elm: Elm327, val target: EcuTarget) {

    private companion object {
        val IDEMPOTENT = setOf(0x10, 0x18, 0x19, 0x1A, 0x21, 0x22, 0x3E)
    }

    /** Sends [request] and returns the positive response (service byte + 0x40 first). */
    suspend fun request(request: ByteArray, responseWindowMs: Int = 300): ByteArray {
        val hex = Hex.encode(request, "")
        val sid = request.u(0)
        // Long window so "7F xx 78 response pending" followed by the real answer is captured in one go.
        var msgs = elm.moduleRequest(target, hex, responseWindowMs)
        var attempts = 0
        while (true) {
            if (msgs.isEmpty()) throw UdsNoResponse(hex, target)
            val final = msgs.lastOrNull { !(it.data.size >= 3 && it.data.u(0) == 0x7F && it.data.u(2) == 0x78) }
            if (final == null) {
                // Only "response pending" arrived inside the window. Re-asking is only safe for reads;
                // writes/routines are never re-sent (the module is already executing them).
                if (sid !in IDEMPOTENT || ++attempts > 3) throw UdsNegativeResponse(sid, 0x78)
                msgs = elm.moduleRequest(target, hex, 1000)
                continue
            }
            val d = final.data
            if (d.size >= 3 && d.u(0) == 0x7F) throw UdsNegativeResponse(d.u(1), d.u(2))
            if (d.u(0) != sid + 0x40) throw UdsNoResponse(hex, target)
            return d
        }
    }

    suspend fun request(hex: String, responseWindowMs: Int = 300) = request(Hex.decode(hex), responseWindowMs)

    suspend fun testerPresent(): Boolean = try { request(byteArrayOf(0x3E, 0x00)); true } catch (e: UdsNegativeResponse) { true } catch (_: Exception) { false }

    /** 0x10 — 01 default, 03 extended. Programming session (02) is deliberately not exposed. */
    suspend fun session(type: Int) {
        require(type == 0x01 || type == 0x03 || type == 0x81 || type == 0x83 || type == 0x90 || type == 0xC0) {
            "Session ${Hex.byte(type)} is not allowed by this app (programming sessions are blocked)"
        }
        request(byteArrayOf(0x10, type.toByte()), 500)
    }

    /** 0x22 ReadDataByIdentifier — returns the data after the DID echo. */
    suspend fun readDid(did: Int): ByteArray {
        val r = request(byteArrayOf(0x22, (did shr 8).toByte(), did.toByte()))
        return r.copyOfRange(3, r.size)
    }

    /** 0x21 ReadDataByLocalIdentifier (KWP2000) — returns data after the LID echo. */
    suspend fun readLocalId(lid: Int): ByteArray {
        val r = request(byteArrayOf(0x21, lid.toByte()))
        return r.copyOfRange(2, r.size)
    }

    /** 0x19 02 — DTCs by status mask (UDS). */
    suspend fun readDtcs(statusMask: Int = 0xFF, sourceName: String): List<Dtc> {
        val r = request(byteArrayOf(0x19, 0x02, statusMask.toByte()), 600)
        val out = ArrayList<Dtc>()
        var i = 3 // 59 02 availabilityMask
        while (i + 3 < r.size) {
            val code = Dtc.decode(r.u(i), r.u(i + 1))
            if (code != null) out += Dtc(code, DtcKind.MODULE, sourceName, udsStatus = r.u(i + 3), failureType = r.u(i + 2))
            i += 4
        }
        return out
    }

    /** 0x18 00 FF00 — KWP2000 read DTCs by status (older Toyota / Nissan modules). */
    suspend fun readDtcsKwp(sourceName: String): List<Dtc> {
        val r = request(byteArrayOf(0x18, 0x00, 0xFF.toByte(), 0x00), 600)
        val out = ArrayList<Dtc>()
        var i = 2 // 58 count
        while (i + 2 < r.size) {
            Dtc.decode(r.u(i), r.u(i + 1))?.let { out += Dtc(it, DtcKind.MODULE, sourceName, udsStatus = r.u(i + 2)) }
            i += 3
        }
        return out
    }

    /** 0x14 FFFFFF — clear all DTC groups in this module (UDS). Falls back to KWP 14 FF00. */
    suspend fun clearDtcs() {
        try {
            request(byteArrayOf(0x14, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()), 1000)
        } catch (e: UdsNegativeResponse) {
            if (e.nrc == 0x13 || e.nrc == 0x11) request(byteArrayOf(0x14, 0xFF.toByte(), 0x00), 1000) else throw e
        }
    }

    /** Standard ISO 14229-1 identification DIDs. */
    suspend fun identification(): Map<String, String> {
        val dids = listOf(
            0xF190 to "VIN", 0xF187 to "Part number", 0xF18A to "Supplier", 0xF18C to "Serial number",
            0xF191 to "Hardware number", 0xF195 to "Software version", 0xF197 to "System name", 0xF181 to "Application software",
        )
        val out = LinkedHashMap<String, String>()
        for ((did, name) in dids) {
            try {
                val data = readDid(did)
                val text = data.map { it.toInt() and 0xFF }
                val printable = text.count { it in 0x20..0x7E }
                out[name] = if (printable >= text.size * 0.8 && text.isNotEmpty())
                    text.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()
                else Hex.encode(data)
            } catch (_: Exception) { /* not supported */ }
        }
        return out
    }
}
