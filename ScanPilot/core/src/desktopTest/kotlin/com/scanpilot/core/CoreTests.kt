package com.scanpilot.core

import com.scanpilot.core.coding.BackupStore
import com.scanpilot.core.coding.CodingBackup
import com.scanpilot.core.coding.CodingEngine
import com.scanpilot.core.coding.VehicleState
import com.scanpilot.core.coding.WriteBlockedException
import com.scanpilot.core.elm.Elm327
import com.scanpilot.core.elm.ElmProtocol
import com.scanpilot.core.elm.EcuTarget
import com.scanpilot.core.elm.ResponseParser
import com.scanpilot.core.formula.Formula
import com.scanpilot.core.obd.Dtc
import com.scanpilot.core.obd.DtcKind
import com.scanpilot.core.obd.ObdService
import com.scanpilot.core.profile.VehicleProfile
import com.scanpilot.core.profile.BundledProfiles
import com.scanpilot.core.scan.DidExplorer
import com.scanpilot.core.scan.ModuleScanner
import com.scanpilot.core.scan.ScanRange
import com.scanpilot.core.sim.Elm327Simulator
import com.scanpilot.core.uds.UdsClient
import com.scanpilot.core.util.Hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CoreTests {

    @Test fun formulas() {
        assertEquals(1726.0, Formula.parse("(A*256+B)/4").eval(listOf(0x1A, 0xF8)))
        assertEquals(-40.0, Formula.parse("A-40").eval(listOf(0)))
        assertEquals(-2.0, Formula.parse("signed8(A)").eval(listOf(0xFE)))
        assertEquals(1.0, Formula.parse("bit(A, 3)").eval(listOf(0x08)))
        assertEquals(7.0, Formula.parse("1 + 2 * 3").eval(listOf()))
        assertEquals(15.0, Formula.parse("(A >> 4) & 0x0F").eval(listOf(0xF0)))
    }

    @Test fun dtcDecoding() {
        assertEquals("P0301", Dtc.decode(0x03, 0x01))
        assertEquals("C0035", Dtc.decode(0x40, 0x35))
        assertEquals("B1234", Dtc.decode(0x92, 0x34))
        assertEquals("U0100", Dtc.decode(0xC1, 0x00))
        assertEquals(null, Dtc.decode(0, 0))
    }

    @Test fun parserSingleAndMultiFrame() {
        val lines = listOf(
            "7E8 10 14 49 02 01 31 48 47",
            "7E9 03 41 0D 00 55 55 55 55",
            "7E8 21 43 52 33 46 39 35 47",
            "7E8 22 41 30 30 30 30 30 30",
        )
        val msgs = ResponseParser.parse(lines, ElmProtocol.CAN_11_500)
        assertEquals(2, msgs.size)
        val vin = msgs.first { it.header == "7E8" }
        assertEquals(20, vin.data.size)
        assertEquals("49 02 01 31 48 47 43 52", Hex.encode(vin.data.copyOfRange(0, 8)))
        val m29 = ResponseParser.parse(listOf("18 DA F1 10 03 7F 22 31 AA AA AA AA"), ElmProtocol.CAN_29_500)
        assertEquals("18DAF110", m29.single().header)
        assertEquals("7F 22 31", Hex.encode(m29.single().data))
    }

    @Test fun targets() {
        assertEquals("7E8", EcuTarget.fromTx("7E0").rx)
        assertEquals("18DAF130", EcuTarget.fromTx("18DA30F1").rx)
    }

    @Test fun profilesParse() {
        BundledProfiles.all.forEach { (name, text) ->
            val p = VehicleProfile.parse(text)
            assertTrue(p.name.isNotBlank(), "profile $name")
        }
        assertEquals(5, BundledProfiles.load().size)
    }

    private class MemBackups : BackupStore {
        val list = mutableListOf<CodingBackup>()
        override suspend fun append(backup: CodingBackup) { list += backup }
        override suspend fun all() = list
    }

    @Test fun endToEndWithSimulator() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sim = Elm327Simulator(scope, latencyMs = 1)
        sim.connect()
        val elm = Elm327(sim)
        val info = elm.initialize()
        assertEquals(ElmProtocol.CAN_11_500, info.protocol)
        val obd = ObdService(elm)

        val supported = obd.supportedPids()
        assertTrue(0x0C in supported && 0x0D in supported && 0x42 in supported, "supported=$supported")

        val v = obd.readPids(listOf(0x0C, 0x0D, 0x05, 0x04, 0x11, 0x42))
        assertEquals(90.0, v[0x05])
        assertTrue((v[0x0C] ?: -1.0) >= 700.0, "rpm ${v[0x0C]}")
        assertEquals(6, v.size, "values=$v")

        val stored = obd.readDtcs(DtcKind.STORED).map { it.code }
        assertEquals(listOf("P0301", "P0420"), stored)
        assertEquals(listOf("P0171"), obd.readDtcs(DtcKind.PENDING).map { it.code })

        val ff = assertNotNull(obd.freezeFrame())
        assertEquals("P0301", ff.dtc)
        assertTrue(ff.values.isNotEmpty())

        val rd = obd.readiness()!!
        assertTrue(rd.milOn); assertEquals(2, rd.dtcCount)

        val id = obd.identity()
        assertEquals(Elm327Simulator.VIN, id.vin)

        assertTrue(obd.clearDtcs())
        assertTrue(obd.readDtcs(DtcKind.STORED).isEmpty())

        // UDS to the demo body module
        val body = UdsClient(elm, EcuTarget("740", "748"))
        assertEquals("DEMO BODY", body.identification()["System name"])
        assertEquals(listOf("B1234"), body.readDtcs(sourceName = "Body").map { it.code })

        // Back to OBD after physical addressing
        assertEquals(90.0, obd.readPids(listOf(0x05))[0x05])

        // Coding through the safety gate
        val profile = VehicleProfile.parse(BundledProfiles.all.getValue("demo.json"))
        val feature = profile.features.first()
        val module = profile.module(feature.moduleId)!!
        var state = VehicleState(0.0, 800.0)
        val backups = MemBackups()
        val coding = CodingEngine(elm, backups, { state }, { 1L })
        val before = coding.read(feature, module)
        assertFailsWith<WriteBlockedException> { coding.write(feature, module, feature.options.last(), profile.id, null) }
        sim.engineRunning = false
        state = VehicleState(0.0, 0.0)
        val target = feature.options.first { it.value != before.bits }
        val res = coding.write(feature, module, target, profile.id, null)
        assertTrue(res.verified, "write verified")
        assertEquals(1, backups.list.size)
        assertTrue(coding.restore(backups.list.single(), module))
        assertEquals(before.bits, coding.read(feature, module).bits)

        // Writes to the engine are always refused, whatever the profile says
        val fakeEngine = module.copy(target = EcuTarget("7E0", "7E8"))
        assertFailsWith<WriteBlockedException> { coding.write(feature, fakeEngine, target, profile.id, null) }

        // Actions always run their restore steps
        val lock = profile.actions.first { it.id == "demo_lock" }
        coding.run(lock, module)
        assertTrue(sim.doorsLocked)
        assertTrue(sim.writeLog.last().startsWith("2F030000"), "restore ran: ${sim.writeLog}")
        state = VehicleState(30.0, 2000.0)
        assertFailsWith<WriteBlockedException> { coding.run(lock, module) }

        // Module scan + DID diff (read-only)
        val found = mutableListOf<String>()
        ModuleScanner(elm).scan(ScanRange.PROFILE, profile.modules, { _, _, _ -> }, { found += it.module.target.tx })
        assertTrue("740" in found)
        val ex = DidExplorer(elm)
        val a = ex.snapshot(module, "A", false, listOf(0x0120..0x0122), false) { _, _ -> }
        sim.bodyDids[0x0121] = byteArrayOf(0x00)
        val b = ex.snapshot(module, "B", false, listOf(0x0120..0x0122), false) { _, _ -> }
        val diff = DidExplorer.diff(a, b)
        assertEquals(listOf("220121"), diff.map { it.request })
        assertEquals(listOf(0 to 0x01), diff.single().changedBytes)

        elm.close()
        scope.cancel()
    }
}
