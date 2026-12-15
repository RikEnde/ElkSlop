// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A machine carried on from a save state runs exactly as the one it was saved from. */
class SaveStateTest {
    private val romDirectory = File(System.getProperty("elkslop.romDirectory") ?: "roms")

    private fun machine(model: ElectronModel): ElectronMachine? {
        val files = listOf("os.rom", "basic.rom", "plus1.rom", "adfs.rom").map { File(romDirectory, it) }
        if (files.any { !it.isFile }) {
            println("Skipping: ROMs not found in $romDirectory")
            return null
        }
        val (os, basic, plus1, adfs) = files.map { it.readBytes() }
        return ElectronMachine(
            os, basic,
            plus1 = if (model.hasPlus1) Plus1(plus1) else null,
            plus3 = if (model.hasPlus3) Plus3(adfs) else null,
        )
    }

    @Test
    fun restoredMachineKeepsInStepWithTheOriginal() {
        val original = machine(ElectronModel.PLUS_1_PLUS_3) ?: return
        val disc = Disc.blank(sides = 1)
        val tape = UefTape.blank()
        original.plus3!!.fdc.drives[0].disc = disc
        original.ula.cassette.port = tape
        original.reset()
        original.runForSeconds(2.5)
        original.type("*MOUNT\r")
        original.runForSeconds(3.0)
        original.type("10 PRINT 6*7\r")
        // Save in the middle of writing the program to disc: the command under way finishes first.
        original.type("SAVE \"PROG\"\r")
        original.runForSeconds(0.2)
        original.finishDiscCommand()
        val image = ElectronSnapshot(
            original.model, original.saveState(), tape, listOf(disc, null), listOf(null, null), mapOf("disc0.name" to "blank"),
        ).toBytes()

        val snapshot = ElectronSnapshot.parse(image)
        assertEquals(ElectronModel.PLUS_1_PLUS_3, snapshot.model)
        assertEquals("blank", snapshot.notes["disc0.name"])
        val copy = machine(snapshot.model)!!
        copy.ula.cassette.port = snapshot.tape
        copy.plus3!!.fdc.drives[0].disc = snapshot.discs[0]
        snapshot.restoreInto(copy)
        assertEquals(original.cpu.state(), copy.cpu.state())

        for (machine in listOf(original, copy)) {
            machine.runForSeconds(4.0)
            machine.type("NEW\r")
            machine.type("LOAD \"PROG\"\r")
            machine.runForSeconds(4.0)
            machine.type("RUN\r")
            machine.runForSeconds(0.5)
        }
        assertEquals(original.clock.ticks, copy.clock.ticks)
        assertEquals(original.cpu.state(), copy.cpu.state())
        assertContentEquals(original.ram, copy.ram)
        assertContentEquals(original.ula.video.copyFrame(), copy.ula.video.copyFrame())
        assertContentEquals(disc.toImage(), snapshot.discs[0]!!.toImage())
        val screen = copy.screenText()
        assertTrue(screen.any { it.trim() == "42" }, screen.joinToString("\n"))
    }

    @Test
    fun aTapeKeepsItsRecordingAndPlace() {
        val original = machine(ElectronModel.ELECTRON) ?: return
        val tape = UefTape.blank()
        original.ula.cassette.port = tape
        original.reset()
        original.runForSeconds(2.0)
        original.type("10 PRINT 6*7\r")
        original.type("SAVE \"PROG\"\r")
        original.type("\r")
        // Partway through recording.
        original.runForSeconds(2.0)
        assertTrue(original.ula.cassette.transmitting)
        val snapshot = ElectronSnapshot.parse(ElectronSnapshot(original.model, original.saveState(), tape).toBytes())
        assertEquals(tape.position, snapshot.tape!!.position)
        val copy = machine(ElectronModel.ELECTRON)!!
        copy.ula.cassette.port = snapshot.tape
        snapshot.restoreInto(copy)
        original.runForSeconds(10.0)
        copy.runForSeconds(10.0)
        assertContentEquals(tape.toUef(), snapshot.tape.toUef())
        assertContentEquals(original.ram, copy.ram)
    }

    @Test
    fun aStateOnlyFitsItsModel() {
        val plus1 = machine(ElectronModel.PLUS_1) ?: return
        plus1.reset()
        plus1.runForSeconds(0.5)
        val state = plus1.saveState()
        val error = assertFailsWith<IllegalArgumentException> { machine(ElectronModel.PLUS_3)!!.restoreState(state) }
        assertTrue("Plus 1" in error.message!!, error.message)
        assertFailsWith<IllegalArgumentException> { machine(ElectronModel.PLUS_1)!!.restoreState(state.copyOf(state.size - 1)) }
    }

    @Test
    fun damagedOrForeignFilesAreRefused() {
        val machine = machine(ElectronModel.ELECTRON) ?: return
        machine.reset()
        val image = ElectronSnapshot(machine.model, machine.saveState()).toBytes()
        assertFailsWith<IllegalArgumentException> { ElectronSnapshot.parse(image.copyOf(image.size - 3)) }
        assertFailsWith<IllegalArgumentException> { ElectronSnapshot.parse("UEF File!".encodeToByteArray() + ByteArray(20)) }
        val newer = image.copyOf().also { it[11] = 99 }
        assertTrue("version" in assertFailsWith<IllegalArgumentException> { ElectronSnapshot.parse(newer) }.message!!)
    }

    @Test
    fun cartridgesComeBackWithTheirImages() {
        val machine = machine(ElectronModel.PLUS_1) ?: return
        val image = ByteArray(0x4000) { (it * 7).toByte() }
        machine.plus1!!.cartridges[1] = Cartridge(image)
        machine.reset()
        machine.runForSeconds(0.5)
        val snapshot = ElectronSnapshot.parse(
            ElectronSnapshot(machine.model, machine.saveState(), cartridges = listOf(null, machine.plus1.cartridges[1])).toBytes(),
        )
        val copy = machine(ElectronModel.PLUS_1)!!
        snapshot.restoreInto(copy)
        assertContentEquals(image, copy.plus1!!.cartridges[1]!!.image)
        assertEquals(null, copy.plus1.cartridges[0])
    }
}
