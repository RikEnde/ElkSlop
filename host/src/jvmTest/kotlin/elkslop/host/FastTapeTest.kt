// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.electron.ElectronMachine
import elkslop.electron.ElectronUla
import elkslop.electron.TapeBit
import elkslop.electron.UefTape
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FastTapeTest {
    private val os = File("../roms/os.rom").readBytes()
    private val basic = File("../roms/basic.rom").readBytes()

    @Test
    fun hurriesOnlyWhileTheTapeMoves() {
        val ula = ElectronUla(ByteArray(0x8000))
        val tape = UefTape.blank()
        repeat(10) { tape.writeBit(TapeBit.ONE) }
        tape.rewind()
        assertFalse(Emulator.tapeMoving(ula.cassette, tape), "the motor is off")

        ula.writeRegister(0xFE07, 0x40) // Motor on, cassette input.
        assertTrue(Emulator.tapeMoving(ula.cassette, tape), "playing")
        assertFalse(Emulator.tapeMoving(ula.cassette, null), "no tape")
        repeat(10) { tape.readBit() }
        assertFalse(Emulator.tapeMoving(ula.cassette, tape), "played to the end")

        ula.writeRegister(0xFE07, 0x44) // Motor on, cassette output.
        assertTrue(Emulator.tapeMoving(ula.cassette, tape), "recording lengthens the tape")
    }

    @Test
    fun fastLoadingLoadsTheWholeProgram() {
        val emulator = Emulator(
            createMachine = { ElectronMachine(os, basic) },
            soundEnabled = false,
            listener = object : Emulator.Listener {
                override fun frameReady(frameCount: Long) {}
                override fun stopped(error: Throwable) { throw AssertionError(error) }
            },
        )
        emulator.fastTape = true
        emulator.insertTape(TapeFile.load(File("../tapes/intro-english.uef")))
        emulator.type("LOAD\"INTRO\"\n", delayFrames = BOOT_FRAMES)
        emulator.start()
        try {
            // Only a hang gets as far as the deadline.
            val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2)
            while (emulator.programSize() != INTRO_SIZE && System.nanoTime() < deadline) Thread.sleep(50)
            assertEquals(INTRO_SIZE, emulator.programSize())
        } finally {
            emulator.stop()
        }
    }

    /** BASIC's TOP - PAGE; LOAD sets TOP by following the program's lines to its end. */
    private fun Emulator.programSize(): Int {
        val size = CompletableFuture<Int>()
        post { size.complete((it.bus.peek(0x12) or (it.bus.peek(0x13) shl 8)) - PAGE) }
        return size.get(30, TimeUnit.SECONDS)
    }

    private companion object {
        const val BOOT_FRAMES = 100
        const val PAGE = 0x0E00
        const val INTRO_SIZE = 4437
    }
}
