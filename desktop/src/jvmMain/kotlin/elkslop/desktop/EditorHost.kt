// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.dap.DapHost
import elkslop.dap.DebugProgram
import elkslop.dap.SourceLine
import elkslop.debugger.DebugTarget
import elkslop.devkit.BuildError
import elkslop.devkit.Devkit
import elkslop.devkit.Program
import elkslop.electron.ElectronLabels
import elkslop.electron.ElectronModel
import elkslop.electron.UefTape
import java.io.File
import java.io.IOException

/**
 * Lets an editor debug assembler sources on [emulator], for `--debug-port`:
 * builds them with the devkit and runs them from tape, as `--run` does.
 *
 * @param model the model running now.
 * @param inserted called with each source whose tape goes in the recorder.
 */
class EditorHost(
    private val emulator: Emulator,
    private val model: () -> ElectronModel,
    private val inserted: (File) -> Unit = {},
    private val close: () -> Unit = {},
) : DapHost {
    private var built: Pair<File, Program>? = null

    override val target: DebugTarget get() = emulator.debugTarget

    override fun build(source: File): DebugProgram {
        if (!source.extension.equals("asm", ignoreCase = true)) {
            throw IOException("Only assembler sources (.asm) can be debugged, not ${source.name}")
        }
        val program = try {
            Devkit.build(source)
        } catch (e: BuildError) {
            throw IOException(e.message, e)
        }
        built = source to program
        val assembly = program.assembly!!
        return DebugProgram(
            source,
            assembly.lines.map { SourceLine(it.address, it.size, it.line) },
            labels = assembly.symbols.filterKeys { it in assembly.labels },
            constants = assembly.symbols.filterKeys { it !in assembly.labels },
            entry = program.file.exec,
        )
    }

    override fun run() {
        val (source, program) = built ?: return
        val cassette = Cassette(UefTape.parse(Devkit.tape(listOf(program))), program.file.runCommand)
        emulator.insertTape(cassette.tape)
        emulator.fastTape = true
        emulator.powerCycle()
        emulator.type(cassette.runCommandOn(model()) + "\n", delayFrames = BOOT_FRAMES)
        inserted(source)
    }

    override fun quit() = close()

    override fun nameOf(address: Int): String? = ElectronLabels.forAddress(address)
}
