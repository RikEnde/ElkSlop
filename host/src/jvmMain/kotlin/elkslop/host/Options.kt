// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.electron.ElectronModel
import java.io.File
import kotlin.system.exitProcess

const val USAGE = """Usage: elkslop [options]
  --model NAME        electron, plus1, plus3 or plus1+3: the Electron alone, or
                      with a Plus 1, a Plus 3 or both (default: electron)
  --roms DIR          Directory with the ROMs (default: built in): os.rom and
                      basic.rom; plus1.rom for the Plus 1, adfs.rom for the Plus 3
  --scale 1|2|3       Window size; 1 is 640 x 512 (default: 1)
  --no-sound          Disable audio output
  --tape FILE         Put a UEF cassette image in the recorder; a BASIC (.bas) or
                      assembler (.asm) source is built onto a tape first
  --run FILE          Put FILE in the recorder as --tape does, load and run its
                      program, with fast loading on. Both also take machine code
                      with its load address in hex, as in hello.bin@1D00
  --disc FILE         Put an ADFS disc image (.adf, or .adl for double-sided) in
                      the Plus 3's drive 0
  --disc1 FILE        Put an ADFS disc image in drive 1
  --boot              Press SHIFT+BREAK once the machine has started, to boot the
                      disc in drive 0
  --cartridge FILE    Put a ROM cartridge image in the Plus 1's front slot; a
                      second --cartridge goes in the rear slot
  --printer FILE      Add what is sent to the Plus 1's printer port to FILE
  --state FILE        Carry on from a save state made with Machine > Save State As
  --type TEXT         Type TEXT after boot; \n starts a new line
  --screenshot FILE   Save a PNG of the window, then exit
  --disassemble A-B   Run without a window, then print the machine code from hex address
                      A to B, as in --disassemble D940-D9FF; with --screenshot, the
                      picture comes from the same run
  --origin ADDR       Number the listing from hex ADDR, for code that is copied there to run
  --frames N          Frames to run before the screenshot or listing (default: 150)
  --break ADDR        Stop at hex ADDR and open the debugger; repeat for more. Without
                      a window (with --disassemble), the run ends there instead and
                      the registers are printed before the listing
  --debug-port N      Let an editor debug .asm sources over the Debug Adapter Protocol
                      on port N of this computer; 0 picks a free one"""

data class Options(
    val model: ElectronModel = ElectronModel.DEFAULT,
    /** Null means the ROMs built into the jar. */
    val romDirectory: File? = null,
    val scale: Int = 1,
    val sound: Boolean = true,
    val tape: File? = null,
    val typeText: String? = null,
    /** A tape or source to load and run, as `--tape` with the command typed. */
    val run: File? = null,
    val screenshot: File? = null,
    /** Frames to run before the screenshot or the listing. */
    val screenshotFrames: Int = 150,
    /** Addresses to disassemble after running headless, or null. */
    val disassemble: IntRange? = null,
    /** Where the code in [disassemble] runs from, if it is copied there first; null for where it is. */
    val origin: Int? = null,
    /** Breakpoints to set before the machine starts. */
    val breakpoints: List<Int> = emptyList(),
    /** Where an editor can connect to debug programs, or null. */
    val debugPort: Int? = null,
    /** Disc images for the Plus 3's drives 0 and 1. */
    val discs: List<File?> = listOf(null, null),
    /** Press SHIFT+BREAK at power-on. */
    val boot: Boolean = false,
    /** Cartridge images for the Plus 1's front slot, then its rear slot. */
    val cartridges: List<File> = emptyList(),
    /** Where the Plus 1's printer output goes. */
    val printer: File? = null,
    /** A save state to carry on from. */
    val state: File? = null,
    /** --model was given, so a state to resume must be that model. */
    val modelChosen: Boolean = false,
) {
    /**
     * The window carries on from where Elkslop was last quit, unless these
     * options set up the machine some other way.
     */
    val resumes: Boolean
        get() = state == null && tape == null && run == null && typeText == null && !boot &&
            discs.all { it == null } && cartridges.isEmpty() && screenshot == null && debugPort == null

    companion object {
        fun parse(args: Array<String>): Options {
            var options = Options()
            var i = 0
            fun value(): String = args.getOrNull(++i) ?: throw IllegalArgumentException("${args[i - 1]} needs a value")
            while (i < args.size) {
                options = when (val arg = args[i]) {
                    "--roms" -> options.copy(romDirectory = File(value()))
                    "--model" -> options.copy(modelChosen = true, model = value().let { name ->
                        ElectronModel.named(name) ?: throw IllegalArgumentException(
                            "--model must be one of " + ElectronModel.entries.joinToString(", ") { it.shortName },
                        )
                    })
                    "--disc" -> options.copy(discs = listOf(File(value()), options.discs[1]))
                    "--disc1" -> options.copy(discs = listOf(options.discs[0], File(value())))
                    "--boot" -> options.copy(boot = true)
                    "--cartridge" -> options.copy(cartridges = options.cartridges + File(value()))
                    "--printer" -> options.copy(printer = File(value()))
                    "--state" -> options.copy(state = File(value()))
                    "--scale" -> options.copy(scale = value().toIntOrNull()?.takeIf { it in 1..3 }
                        ?: throw IllegalArgumentException("--scale must be 1, 2 or 3"))
                    "--no-sound" -> options.copy(sound = false)
                    "--tape" -> options.copy(tape = File(value()))
                    "--type" -> options.copy(typeText = value().replace("\\n", "\n"))
                    "--run" -> options.copy(run = File(value()))
                    "--screenshot" -> options.copy(screenshot = File(value()))
                    "--frames" -> options.copy(screenshotFrames = value().toIntOrNull()?.takeIf { it > 0 }
                        ?: throw IllegalArgumentException("--frames must be a positive number"))
                    "--disassemble" -> options.copy(disassemble = parseRange(value()))
                    "--origin" -> options.copy(origin = address(value())
                        ?: throw IllegalArgumentException("--origin needs a hex address, as in 0E00"))
                    "--debug-port" -> options.copy(debugPort = value().toIntOrNull()?.takeIf { it in 0..0xFFFF }
                        ?: throw IllegalArgumentException("--debug-port must be from 0 to 65535"))
                    "--break" -> options.copy(breakpoints = options.breakpoints + (address(value())
                        ?: throw IllegalArgumentException("--break needs a hex address, as in 3FB6")))
                    "--help", "-h" -> {
                        println(USAGE)
                        exitProcess(0)
                    }
                    else -> throw IllegalArgumentException("Unknown option: $arg")
                }
                i++
            }
            if (options.run != null && (options.tape != null || options.typeText != null)) {
                throw IllegalArgumentException("--run puts in its own tape and types its own command: no --tape or --type with it")
            }
            if (options.debugPort != null && (options.disassemble != null || options.screenshot != null)) {
                throw IllegalArgumentException("--debug-port needs the window: no --disassemble or --screenshot with it")
            }
            if (options.origin != null && options.disassemble == null) {
                throw IllegalArgumentException("--origin only goes with --disassemble")
            }
            val model = options.model
            if (!model.hasPlus3 && (options.discs.any { it != null } || options.boot)) {
                throw IllegalArgumentException("--disc, --disc1 and --boot need the Plus 3's drive: add --model plus3 or plus1+3")
            }
            if (!model.hasPlus1 && (options.cartridges.isNotEmpty() || options.printer != null)) {
                throw IllegalArgumentException("--cartridge and --printer need a Plus 1: add --model plus1 or plus1+3")
            }
            if (options.state != null && (options.modelChosen || options.discs.any { it != null } || options.cartridges.isNotEmpty() ||
                    options.tape != null || options.run != null || options.disassemble != null)
            ) {
                throw IllegalArgumentException("--state brings its own model, tape, discs and cartridges: no --model, --tape, --run, --disc or --cartridge with it")
            }
            if (options.cartridges.size > 2) {
                throw IllegalArgumentException("The Plus 1 has two cartridge slots: at most two --cartridge")
            }
            return options
        }

        /** A hex address such as `D940`, `$D940`, `&D940` or `0xD940`, or null. */
        private fun address(text: String): Int? =
            text.trim().removePrefix("$").removePrefix("&").removePrefix("0x")
                .toIntOrNull(16)?.takeIf { it in 0..0xFFFF }

        /** `D940-D9FF`, or `$D940-$D9FF`, in hex; a single address gives one byte's worth. */
        private fun parseRange(text: String): IntRange {
            val parts = text.split("-")
            val start = address(parts[0])
            val end = if (parts.size == 2) address(parts[1]) else start.takeIf { parts.size == 1 }
            if (start == null || end == null || end < start) {
                throw IllegalArgumentException("--disassemble needs hex addresses START-END, as in D940-D9FF")
            }
            return start..end
        }
    }
}
