// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.Disc
import elkslop.electron.ElectronModel
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** --model and the options for the Plus 1 and Plus 3, headless, on the built-in ROMs. */
class ModelOptionsTest {
    private val welcome = File("../discs/welcome.adf").takeIf { it.isFile } ?: File("discs/welcome.adf")

    private fun temporary(suffix: String, bytes: ByteArray? = null): File =
        File.createTempFile("elkslop", suffix).apply {
            deleteOnExit()
            if (bytes != null) writeBytes(bytes) else delete()
        }

    @Test
    fun parsesModels() {
        assertEquals(ElectronModel.ELECTRON, Options.parse(arrayOf()).model)
        assertEquals(ElectronModel.PLUS_1_PLUS_3, Options.parse(arrayOf("--model", "plus1+3")).model)
        val error = assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--model", "plus2")) }
        assertTrue("electron, plus1, plus3, plus1+3" in error.message!!, error.message)
    }

    @Test
    fun expansionOptionsNeedTheirExpansion() {
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--disc", "a.adf")) }
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--model", "plus1", "--boot")) }
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--model", "plus3", "--cartridge", "a.rom")) }
        assertFailsWith<IllegalArgumentException> { Options.parse(arrayOf("--printer", "out.txt")) }
        assertFailsWith<IllegalArgumentException> {
            Options.parse(arrayOf("--model", "plus1", "--cartridge", "a", "--cartridge", "b", "--cartridge", "c"))
        }
        val options = Options.parse(arrayOf("--model", "plus1+3", "--disc1", "b.adl", "--cartridge", "a.rom", "--boot"))
        assertEquals(listOf(null, File("b.adl")), options.discs)
        assertEquals(listOf(File("a.rom")), options.cartridges)
        assertTrue(options.boot)
    }

    @Test
    fun builtInRomsMakeEveryModel() {
        for (model in ElectronModel.entries) {
            assertEquals(model, Roms.load(null, model).newMachine(model).model)
        }
    }

    @Test
    fun bootsTheWelcomeDisc() {
        val options = Options(model = ElectronModel.PLUS_3, discs = listOf(welcome, null), boot = true, screenshotFrames = 1200)
        val machine = runHeadless(Roms.load(null, options.model), options).machine
        // The Welcome program leaves the boot screen's MODE 6 for its own title page.
        assertNotEquals(6, machine.ula.video.mode)
        assertTrue(machine.plus3!!.fdc.drives[0].headTrack > 0, "the disc was read beyond track 0")
    }

    @Test
    fun runsATapeOnThePlus3() {
        // ADFS is the filing system after power-on: --run types *TAPE first.
        val source = temporary(".bas", "?&70 = 42\n".toByteArray())
        val cassette = Cassette.open(source)
        assertEquals("*TAPE\n" + cassette.runCommand, cassette.runCommandOn(ElectronModel.PLUS_3))
        assertEquals(cassette.runCommand, cassette.runCommandOn(ElectronModel.PLUS_1))
        val options = Options(model = ElectronModel.PLUS_1_PLUS_3, run = source, screenshotFrames = 1)
        val machine = runHeadless(Roms.load(null, options.model), options).machine
        repeat(400) { machine.runForTicks(40_000) }
        assertEquals(42, machine.bus.peek(0x70))
    }

    @Test
    fun printsToAFile() {
        val printout = temporary(".txt")
        val options = Options(model = ElectronModel.PLUS_1, printer = printout, typeText = "VDU2:PRINT \"HI\":VDU3\n", screenshotFrames = 50)
        runHeadless(Roms.load(null, options.model), options)
        assertEquals("HI\r", printout.readText())
    }

    @Test
    fun loadsACartridge() {
        // A service ROM that leaves 42 at &70 when the OS calls it at reset.
        val rom = ByteArray(0x4000) { 0xFF.toByte() }
        val header = listOf(0x00, 0x00, 0x00, 0x4C, 0x20, 0x80, 0x82, 0x0D, 0x01) + "TEST".map { it.code } + 0 + "(C)".map { it.code } + 0
        header.forEachIndexed { i, b -> rom[i] = b.toByte() }
        listOf(0xC9, 0x01, 0xD0, 0x06, 0x48, 0xA9, 42, 0x85, 0x70, 0x68, 0x60).forEachIndexed { i, b -> rom[0x20 + i] = b.toByte() }
        val cartridge = temporary(".rom", rom)
        val options = Options(model = ElectronModel.PLUS_1, cartridges = listOf(cartridge), screenshotFrames = 150)
        val machine = runHeadless(Roms.load(null, options.model), options).machine
        assertEquals(42, machine.bus.peek(0x70))
        assertFailsWith<IOException> { loadCartridge(temporary(".rom", ByteArray(100))) }
    }

    @Test
    fun discFilesKeepTheirSides() {
        val disc = Disc.blank(2)
        val adl = temporary(".adl")
        DiscFile.save(disc, adl)
        assertContentEquals(disc.toImage(), DiscFile.load(adl).toImage())
        assertEquals(2, DiscFile.load(adl).sides)
        assertFailsWith<IOException> { DiscFile.save(disc, temporary(".adf")) }
        assertFailsWith<IOException> { DiscFile.save(Disc.blank(1), temporary(".adl")) }
        assertEquals(1, DiscFile.load(welcome).sides)
    }
}
