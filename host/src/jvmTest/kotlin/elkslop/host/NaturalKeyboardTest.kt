// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.electron.ElectronKey
import elkslop.electron.ElectronMachine
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class NaturalKeyboardTest {
    private val romDirectory = File(System.getProperty("elkslop.romDirectory") ?: "../roms")

    @Test
    fun typesWithShiftInEitherState() {
        val rig = rig()
        rig.tap('=')
        rig.withShift { tap(':') }
        rig.withShift { tap('@') }
        rig.withShift { tap('"') }
        rig.withShift { tap('{') }
        rig.tap(']')
        rig.tap('a')
        rig.withShift { tap('A') }
        assertEquals("=:@\"{]Aa", rig.typed())
    }

    @Test
    fun fastRolloverKeepsEverySymbol() {
        val rig = rig()
        for (char in "A=B;") {
            // Each key goes down only a frame after the last, and goes up later.
            rig.natural.keyDown(char.code, stroke(char))
            rig.frames(1)
        }
        rig.frames(8)
        "A=B;".forEach { rig.natural.keyUp(it.code) }
        rig.frames(10)
        assertEquals("A=B;", rig.typed().replace(Regex(";+$"), ";"))
    }

    @Test
    fun aSharedKeyIsReleasedBetweenCharacters() {
        val rig = rig()
        // - and = share a key on the Electron, and = then - go down a frame apart.
        rig.natural.keyDown('='.code, stroke('='))
        rig.frames(1)
        rig.natural.keyDown('-'.code, stroke('-'))
        rig.frames(8)
        rig.natural.keyUp('='.code)
        rig.natural.keyUp('-'.code)
        rig.frames(10)
        assertEquals("=-", rig.typed())
    }

    @Test
    fun hostRepeatsDoNotRetypeAndFastRepeatsTypeTwice() {
        val rig = rig()
        repeat(3) {
            rig.natural.keyDown('='.code, stroke('='))
            rig.frames(1)
        }
        rig.natural.keyUp('='.code)
        rig.natural.keyDown('='.code, stroke('='))
        rig.frames(3)
        rig.natural.keyUp('='.code)
        rig.frames(10)
        assertEquals("==", rig.typed())
    }

    @Test
    fun funcAndDigitStillGiveAFunctionKey() {
        val rig = rig()
        val typer = TextTyper()
        typer.enqueue("*KEY1 PRINT 6*7|M\n")
        while (typer.busy) {
            typer.onFrame(rig.machine)
            rig.machine.runForTicks(FRAME_TICKS)
        }
        rig.frames(10)
        rig.natural.modifier(ElectronKey.FUNC, down = true)
        rig.frames(2)
        rig.tap('1', NaturalStroke(ElectronKey.DIGIT_1))
        rig.natural.modifier(ElectronKey.FUNC, down = false)
        rig.frames(10)
        assert(rig.screen().any { it.trim() == "42" }) { rig.screen().joinToString("\n") }
    }

    /** What a front end sends for [char]: a letter follows the host's modifiers, a symbol overrides them. */
    private fun stroke(char: Char): NaturalStroke =
        if (char.isLetter()) NaturalStroke(ElectronKey.valueOf(char.uppercase())) else CharacterKeys.naturalStroke(char)!!

    private inner class Rig(val machine: ElectronMachine) {
        val natural = NaturalKeyboard()

        fun frames(count: Int) = repeat(count) {
            natural.onFrame(machine.keyboard)
            machine.runForTicks(FRAME_TICKS)
        }

        fun tap(char: Char, stroke: NaturalStroke = stroke(char)) {
            natural.keyDown(char.code, stroke)
            frames(4)
            natural.keyUp(char.code)
            frames(4)
        }

        fun withShift(action: Rig.() -> Unit) {
            natural.modifier(ElectronKey.SHIFT, down = true)
            frames(3)
            action()
            natural.modifier(ElectronKey.SHIFT, down = false)
            frames(3)
        }

        /** The input line, without its prompt and cursor. */
        fun typed() = screen().last { it.startsWith(">") }.removePrefix(">").removeSuffix("_")

        fun screen(): List<String> = machine.screenText()
    }

    private fun rig(): Rig {
        val os = File(romDirectory, "os.rom")
        val basic = File(romDirectory, "basic.rom")
        return Rig(ElectronMachine(os.readBytes(), basic.readBytes()).apply {
            reset()
            runForTicks(FRAME_TICKS * 100)
        })
    }

    private companion object {
        const val FRAME_TICKS = 40_000
    }
}
