// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/**
 * Everything needed to carry on later where an Electron left off: its
 * [model], its [machine] state ([ElectronMachine.saveState]), and the tape,
 * discs and cartridges in it. The ROMs are not included, since every copy
 * of the emulator has them.
 *
 * A host that saves a disc to a file can leave it out ([discs] null) and
 * read the file again, so a disc changed outside the emulator isn't
 * overwritten by an older copy. [notes] are the host's, such as the files
 * the media came from.
 */
class ElectronSnapshot(
    val model: ElectronModel,
    val machine: ByteArray,
    val tape: UefTape? = null,
    /** Drives 0 and 1. */
    val discs: List<Disc?> = listOf(null, null),
    /** The Plus 1's front and rear slots. */
    val cartridges: List<Cartridge?> = listOf(null, null),
    val notes: Map<String, String> = emptyMap(),
) {
    init {
        require(discs.size == 2 && cartridges.size == 2)
    }

    fun toBytes(): ByteArray {
        val out = StateWriter()
        for (c in MAGIC) out.byte(c.code)
        out.int(VERSION)
        out.string(model.shortName)
        out.bytes(machine)
        out.boolean(tape != null)
        tape?.saveState(out)
        for (disc in discs) {
            out.boolean(disc != null)
            disc?.saveState(out)
        }
        for (cartridge in cartridges) {
            out.boolean(cartridge != null)
            cartridge?.let { out.bytes(it.image) }
        }
        out.int(notes.size)
        for ((key, value) in notes) {
            out.string(key)
            out.string(value)
        }
        return out.toByteArray()
    }

    /** Puts the cartridges into a fresh [ElectronMachine] of [model], then its state; the tape and discs are the host's to attach. */
    fun restoreInto(target: ElectronMachine) {
        require(target.model == model) { "The saved state is for the ${model.title}, not the ${target.model.title}" }
        target.plus1?.let { cartridges.toTypedArray().copyInto(it.cartridges) }
        target.restoreState(machine)
    }

    companion object {
        private const val MAGIC = "ELKSTATE"

        /** Changes whenever the layout of any part does; older states are then not read. */
        const val VERSION = 1

        /**
         * Reads what [toBytes] wrote.
         * @throws IllegalArgumentException if it isn't a snapshot, is from another version, or is damaged.
         */
        fun parse(bytes: ByteArray): ElectronSnapshot {
            val input = StateReader(bytes)
            require(bytes.size > MAGIC.length && MAGIC.all { input.byte() == it.code }) { "Not an Elkslop save state" }
            val version = input.int()
            require(version == VERSION) { "The save state is from another version of Elkslop ($version, not $VERSION)" }
            val model = ElectronModel.named(input.string()) ?: throw IllegalArgumentException("The save state is damaged")
            val machine = input.bytes()
            val tape = if (input.boolean()) UefTape.restoreState(input) else null
            val discs = List(2) { if (input.boolean()) Disc.restoreState(input) else null }
            val cartridges = List(2) { if (input.boolean()) Cartridge(input.bytes()) else null }
            val notes = LinkedHashMap<String, String>()
            repeat(input.int(0..1000)) { notes[input.string()] = input.string() }
            require(input.atEnd) { "The save state is damaged" }
            return ElectronSnapshot(model, machine, tape, discs, cartridges, notes)
        }
    }
}
