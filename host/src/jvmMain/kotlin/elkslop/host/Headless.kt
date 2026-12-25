// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.cpu.Debugger
import elkslop.cpu.Disassembler
import elkslop.electron.ElectronKey
import elkslop.electron.ElectronMachine

/** Frames the OS needs to start before typing; the window waits as long. */
const val BOOT_FRAMES = 100

/** How long SHIFT is held for SHIFT+BREAK: the OS reads it while it restarts. */
const val SHIFT_BREAK_FRAMES = 25

/** The machine after [runHeadless], and the breakpoint it stopped at, if it did. */
class HeadlessRun(val machine: ElectronMachine, val breakpoint: Int?)

/**
 * Builds a machine and runs [Options.screenshotFrames] frames (50ths of a
 * second) as fast as possible, with the tape, discs, cartridges, printer,
 * boot and text from [options], and on until the text is typed. The tape plays
 * only if the text starts it. Disc changes are not saved.
 *
 * With [Options.breakpoints], the run ends as soon as the CPU is about to
 * execute one of them; the frame count is then the most it runs.
 */
fun runHeadless(roms: Roms, options: Options): HeadlessRun {
    val machine = roms.newMachine(options.model)
    val cassette = (options.run ?: options.tape)?.let { Cassette.open(it) }
    cassette?.let { machine.ula.cassette.port = it.tape }
    for ((drive, disc) in options.discs.withIndex()) {
        if (disc != null) machine.plus3?.fdc?.drives?.get(drive)?.disc = DiscFile.load(disc)
    }
    for ((slot, file) in options.cartridges.withIndex()) machine.plus1?.cartridges?.set(slot, loadCartridge(file))
    options.printer?.let { file ->
        file.absoluteFile.parentFile?.mkdirs()
        machine.plus1?.printer = { file.appendBytes(byteArrayOf(it.toByte())) }
    }
    machine.reset()
    val typer = TextTyper()
    // ADFS leaves the drive alone at power-on, so boot with a SHIFT+BREAK once the machine is up.
    if (options.boot) {
        typer.enqueueChord(listOf(ElectronKey.SHIFT), holdFrames = SHIFT_BREAK_FRAMES, delayFrames = BOOT_FRAMES) { it.reset() }
    }
    val text = if (options.run != null) cassette!!.runCommandOn(options.model) + "\n" else options.typeText
    text?.let { typer.enqueue(it, delayFrames = BOOT_FRAMES) }
    val debugger = Debugger(machine.bus::peek)
    for (address in options.breakpoints) debugger.setBreakpoint(address)
    var frames = 0
    while (frames < options.screenshotFrames || typer.busy) {
        typer.onFrame(machine)
        val video = machine.ula.video
        val frame = video.frameNumber
        while (video.frameNumber == frame) {
            if (debugger.active && debugger.shouldStop(machine.cpu)) {
                return HeadlessRun(machine, machine.cpu.programCounter)
            }
            machine.step()
        }
        frames++
    }
    return HeadlessRun(machine, null)
}

/**
 * A listing of [range] as the CPU sees memory after [runHeadless]: RAM, the
 * paged ROM or the OS, as the paging is then. Reading for it changes nothing.
 * The listing numbers the code from [origin], where it will run once copied.
 */
fun disassemble(machine: ElectronMachine, range: IntRange, origin: Int = range.first): String =
    Disassembler(machine.bus::peek).listing(range.first, range.last, origin)
