// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Plus 1 and Plus 3 on the real ROMs from roms/: the Expansion ROM and
 * ADFS drive them as they would the hardware. Skipped, with a message, if the
 * ROMs are missing.
 */
class ExpansionRomTest {
    private val romDirectory = File(System.getProperty("elkslop.romDirectory") ?: "roms")
    private val welcome = File(romDirectory, "../discs/welcome.adf")

    @Test
    fun eachModelBootsWithItsRoms() {
        for (model in ElectronModel.entries) {
            val machine = machine(model) ?: return
            machine.runForSeconds(2.5)
            machine.type("*HELP\r")
            machine.runForSeconds(1.0)
            val screen = machine.screenText()
            val text = screen.joinToString("\n")
            assertTrue(screen.any { it.startsWith("Acorn Electron") }, text)
            assertEquals(model.hasPlus3, screen.any { it == "Acorn ADFS" }, "${model.title}:\n$text")
            assertEquals(model.hasPlus1, screen.any { it == "Expansion 1.00" }, "${model.title}:\n$text")
            assertTrue(screen.any { it.startsWith("BASIC") }, text)
        }
    }

    @Test
    fun adfsCataloguesTheWelcomeDisc() {
        val machine = machine(ElectronModel.PLUS_3) ?: return
        machine.plus3!!.fdc.drives[0].disc = Disc.parse(welcome.readBytes(), 1)
        machine.runForSeconds(2.5)
        machine.type("*CAT\r")
        machine.runForSeconds(4.0)
        val screen = machine.screenText()
        val text = screen.joinToString("\n")
        assertTrue(screen.any { it.startsWith("Welcome") && it.endsWith("(04)") }, text)
        assertTrue(screen.any { it.startsWith("!BOOT") && "Help" in it }, text)
        machine.saveFrame(File("build/test-frames/plus3-cat.png"))
    }

    @Test
    fun savesAndLoadsAProgramOnABlankDisc() {
        val machine = machine(ElectronModel.PLUS_3) ?: return
        val disc = Disc.blank(sides = 1)
        machine.plus3!!.fdc.drives[0].disc = disc
        machine.runForSeconds(2.5)
        // ADFS has no current directory until the disc is mounted, as on the real thing.
        machine.type("*MOUNT\r")
        machine.runForSeconds(3.0)
        machine.type("10 PRINT 6*7\r")
        machine.type("SAVE \"PROG\"\r")
        machine.runForSeconds(4.0)
        assertTrue(disc.changes > 0, "the disc was written:\n" + machine.screenText().joinToString("\n"))
        machine.type("NEW\r")
        machine.type("LOAD \"PROG\"\r")
        machine.runForSeconds(4.0)
        machine.type("RUN\r")
        machine.runForSeconds(0.5)
        val screen = machine.screenText()
        assertTrue(screen.any { it.trim() == "42" }, screen.joinToString("\n"))
        // The file is in the root directory of the image saved from the disc.
        val image = disc.toImage()
        val name = (0 until 4).map { (image[2 * Disc.SECTOR_SIZE + 5 + it].toInt() and 0x7F).toChar() }.joinToString("")
        assertEquals("PROG", name)
    }

    @Test
    fun plus1ReadsTheJoysticks() {
        val machine = machine(ElectronModel.PLUS_1) ?: return
        val plus1 = machine.plus1!!
        machine.runForSeconds(2.5)
        plus1.joysticks[0].x = 0 // Full right.
        plus1.joysticks[0].y = 255 // Full up.
        plus1.joysticks[1].fire = true
        machine.type("PRINT ADVAL(1);\" \";ADVAL(2);\" \";ADVAL(0) AND 3\r")
        machine.runForSeconds(1.0)
        val screen = machine.screenText()
        assertTrue(screen.any { it.split(" ").filter(String::isNotEmpty) == listOf("0", "65280", "2") }, screen.joinToString("\n"))
    }

    @Test
    fun plus1PrintsToItsPrinterPort() {
        val machine = machine(ElectronModel.PLUS_1) ?: return
        val printed = StringBuilder()
        machine.plus1!!.printer = { printed.append(it.toChar()) }
        machine.runForSeconds(2.5)
        machine.type("VDU2:PRINT \"HI\":VDU3\r")
        machine.runForSeconds(1.0)
        assertEquals("HI\r", printed.toString())
    }

    @Test
    fun plus1RunsTheRomInACartridge() {
        // A service ROM that leaves 42 at &70 when the OS calls it at reset (service call 1).
        val rom = ByteArray(0x4000) { 0xFF.toByte() }
        val header = listOf(0x00, 0x00, 0x00, 0x4C, 0x20, 0x80, 0x82, 0x0D, 0x01) +
            "TEST".map { it.code } + 0 + "(C)".map { it.code } + 0
        header.forEachIndexed { i, b -> rom[i] = b.toByte() }
        // CMP #1: BNE out: PHA: LDA #42: STA &70: PLA: out RTS
        listOf(0xC9, 0x01, 0xD0, 0x06, 0x48, 0xA9, 42, 0x85, 0x70, 0x68, 0x60).forEachIndexed { i, b -> rom[0x20 + i] = b.toByte() }
        for (slot in 0..1) {
            val machine = machine(ElectronModel.PLUS_1) ?: return
            machine.plus1!!.cartridges[slot] = Cartridge(rom)
            machine.runForSeconds(2.5)
            assertEquals(42, machine.ram[0x70].toInt(), "slot $slot")
        }
        val machine = machine(ElectronModel.ELECTRON) ?: return
        machine.runForSeconds(2.5)
        assertFalse(machine.ram[0x70].toInt() == 42, "no Plus 1, no cartridge")
    }

    private fun machine(model: ElectronModel): ElectronMachine? {
        val files = listOf("os.rom", "basic.rom", "plus1.rom", "adfs.rom").map { File(romDirectory, it) }
        if (files.any { !it.isFile } || !welcome.isFile) {
            println("Skipping: ROMs or the Welcome disc not found beside $romDirectory")
            return null
        }
        val (os, basic, plus1, adfs) = files.map { it.readBytes() }
        return ElectronMachine(
            os, basic,
            plus1 = if (model.hasPlus1) Plus1(plus1) else null,
            plus3 = if (model.hasPlus3) Plus3(adfs) else null,
        ).also { it.reset() }
    }
}
