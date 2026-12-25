// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Boots the real OS and BASIC ROMs from roms/. */
class RomBootTest {
    private val romDirectory = File(System.getProperty("elkslop.romDirectory") ?: "roms")
    private val os = File(romDirectory, "os.rom")
    private val basic = File(romDirectory, "basic.rom")

    @Test
    fun screenDrawnFromMemoryMatchesTheFrame() {
        val machine = ElectronMachine(os.readBytes(), basic.readBytes())
        machine.reset()
        machine.runForSeconds(2.0)
        val drawn = IntArray(UlaVideo.WIDTH * UlaVideo.HEIGHT)
        for (mode in 0..6) {
            machine.type("MODE $mode\r")
            machine.runForSeconds(0.5)
            // Scroll, so the screen start moves and the picture wraps round memory.
            repeat(35) { machine.type("\r") }
            machine.type("PRINT 42\r")
            // The OS flashes the cursor between frames, so allow a few tries.
            machine.runForSeconds(0.2)
            val matches = (1..60).any {
                machine.runForSeconds(0.02)
                machine.ula.video.drawScreenInto(drawn)
                drawn.contentEquals(machine.ula.video.copyFrame())
            }
            assertTrue(matches, "MODE $mode")
        }
    }

    @Test
    fun runsTypedBasicStatement() = withMachine { machine ->
        machine.runForSeconds(2.0)
        machine.type("PRINT 6*7\r")
        machine.runForSeconds(0.5)
        val screen = machine.screenText()
        assertTrue(screen.any { it == ">PRINT 6*7" }, screen.joinToString("\n"))
        assertTrue(screen.any { it.trim() == "42" }, screen.joinToString("\n"))
        machine.saveFrame(File("build/test-frames/basic-print.png"))
    }

    @Test
    fun rendersMode2ColourBars() = withMachine { machine ->
        machine.runForSeconds(2.0)
        machine.type("MODE2:FORC=0TO7:COLOUR128+C:PRINTSPC20;:NEXT\r")
        machine.runForSeconds(1.0)
        machine.saveFrame(File("build/test-frames/mode2-colours.png"))
        assertEquals(2, machine.ula.video.mode)
        val expected = listOf(0x000000, 0xFF0000, 0x00FF00, 0xFFFF00, 0x0000FF, 0xFF00FF, 0x00FFFF, 0xFFFFFF)
        for ((row, rgb) in expected.withIndex()) {
            assertEquals(rgb, machine.ula.video.pixel(320, row * 8 + 4), "row $row")
        }
    }

    private fun withMachine(block: (ElectronMachine) -> Unit) {
        val machine = ElectronMachine(os.readBytes(), basic.readBytes())
        machine.reset()
        block(machine)
    }
}
