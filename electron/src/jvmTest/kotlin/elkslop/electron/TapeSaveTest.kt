// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Saves a BASIC program to a blank tape through the OS, then loads it back on a fresh machine. */
class TapeSaveTest {
    private val romDirectory = File(System.getProperty("elkslop.romDirectory") ?: "roms")

    private fun machine() =
        ElectronMachine(File(romDirectory, "os.rom").readBytes(), File(romDirectory, "basic.rom").readBytes())

    @Test
    fun savedProgramLoadsBack() {
        val tape = UefTape.blank()
        val saver = machine()
        saver.ula.cassette.port = tape
        saver.reset()
        saver.runForSeconds(2.0)
        saver.type("10 PRINT 6*7\r")
        saver.type("SAVE \"PROG\"\r")
        saver.runForSeconds(0.5)
        assertTrue(saver.screenText().any { it.contains("RECORD then RETURN") }, saver.screenText().joinToString("\n"))
        saver.type("\r")
        saver.runForSeconds(15.0)
        assertTrue(!saver.ula.cassette.motorRunning, "the OS stops the motor after saving")
        assertTrue(tape.seconds > 3, "recorded ${tape.seconds} s")

        // Through a UEF image, as Save Tape As writes it.
        val image = tape.toUef()
        val copy = UefTape.parse(image)
        assertEquals(tape.length, copy.length)
        assertEquals(image.toList(), copy.toUef().toList())

        val loader = machine()
        loader.ula.cassette.port = copy
        loader.reset()
        loader.runForSeconds(2.0)
        loader.type("CHAIN \"PROG\"\r")
        loader.runForSeconds(15.0)
        val screen = loader.screenText()
        assertTrue(screen.any { it.trim() == "42" }, screen.joinToString("\n"))
    }
}
