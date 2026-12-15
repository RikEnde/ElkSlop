// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.Cpu6502
import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/**
 * Owns one machine's hardware; UI, file loading and real-time pacing live
 * outside. A [Plus1] or [Plus3], or both, may be on the expansion connector.
 */
class ElectronMachine(
    osRom: ByteArray,
    basicRom: ByteArray,
    readback: UlaReadback = UlaReadback.ISSUE_6_FE,
    val plus1: Plus1? = null,
    val plus3: Plus3? = null,
) {
    val ram = ByteArray(0x8000)
    val keyboard = KeyboardMatrix()
    val ula = ElectronUla(ram)
    val clock = ElectronClock(ula)
    private val expansions: List<Expansion> = listOfNotNull(plus1, plus3)
    val bus = ElectronMemoryBus(ram, osRom, basicRom, ula, clock, keyboard, readback, expansions)
    val cpu = Cpu6502(bus)

    /** The model this machine is: which expansions it has. */
    val model: ElectronModel get() = ElectronModel.entries.first { it.hasPlus1 == (plus1 != null) && it.hasPlus3 == (plus3 != null) }

    init {
        clock.expansions = expansions.toTypedArray()
    }

    /** Fetch the reset vector. BREAK preserves RAM and ULA state/power-on history, and resets the expansions. */
    fun reset() {
        for (expansion in expansions) expansion.reset()
        cpu.reset()
        cpu.irqAsserted = ula.irqAsserted
    }

    /** Execute one CPU instruction/interrupt; return elapsed machine ticks. */
    fun step(): Int {
        val before = clock.ticks
        cpu.irqAsserted = ula.irqAsserted
        cpu.step()
        cpu.irqAsserted = ula.irqAsserted
        return (clock.ticks - before).toInt()
    }

    /** Run until at least count ticks have elapsed; stops at an instruction boundary. */
    fun runForTicks(count: Int) {
        require(count >= 0)
        val start = clock.ticks
        while (clock.ticks - start < count) step()
    }

    /**
     * The machine's state: CPU, RAM, ULA and expansions, enough for
     * [restoreState] on a machine of the same [model] to carry on exactly
     * here. The ROMs and the media (tape, discs, cartridges) are not in it:
     * [ElectronSnapshot] keeps those. Keys held now are not kept.
     * Call [finishDiscCommand] first, as a disc command can't be kept.
     */
    fun saveState(): ByteArray {
        val out = StateWriter()
        out.string(model.shortName)
        cpu.saveState(out)
        out.bytes(ram)
        out.long(clock.ticks)
        out.int(bus.expansionPage)
        ula.save(out)
        plus1?.save(out)
        plus3?.save(out)
        return out.toByteArray()
    }

    /**
     * Carries on from [state], which [saveState] made on this model. The media
     * must already be in, as must the cartridges the state was saved with.
     * @throws IllegalArgumentException if [state] is from another model or damaged;
     * the machine is then in no fit state to run.
     */
    fun restoreState(state: ByteArray) {
        val input = StateReader(state)
        val saved = input.string()
        require(saved == model.shortName) { "The saved state is for ${ElectronModel.named(saved)?.title ?: saved}, not the ${model.title}" }
        cpu.restoreState(input)
        val savedRam = input.bytes()
        require(savedRam.size == ram.size) { "The save state is damaged" }
        savedRam.copyInto(ram)
        clock.restore(input.long())
        bus.restoreExpansionPage(input.int(0..0x0F))
        ula.restore(input)
        plus1?.restore(input)
        plus3?.restore(input)
        require(input.atEnd) { "The save state is damaged" }
        keyboard.releaseAll()
    }

    /**
     * Runs on until the Plus 3's disc controller is between commands, for at
     * most [limitTicks]: a command waiting on an empty drive never ends.
     */
    fun finishDiscCommand(limitTicks: Int = 2 * ElectronClock.TICKS_PER_SECOND) {
        val fdc = plus3?.fdc ?: return
        val start = clock.ticks
        while (fdc.commandRunning && clock.ticks - start < limitTicks) step()
    }

    fun requestNmi() {
        ula.notifyNmi()
        cpu.requestNmi()
    }
}
