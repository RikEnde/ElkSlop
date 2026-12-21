// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.cpu.Debugger
import elkslop.cpu.Disassembler
import elkslop.electron.Cartridge
import elkslop.electron.ElectronKey
import elkslop.electron.ElectronMachine
import elkslop.electron.ElectronModel
import elkslop.electron.Plus1
import elkslop.electron.Plus3
import elkslop.electron.UlaVideo
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager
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
                      program, with fast loading on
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

/**
 * The ROMs (© Acorn), read as each model needs them:
 *
 * | Model | Files |
 * |---|---|
 * | Electron | `os.rom` (OS 1.00), `basic.rom` (BASIC II) |
 * | Plus 1 | and `plus1.rom` (Expansion 1.00, 4 KiB) |
 * | Plus 3 | and `adfs.rom` (ADFS 1.00) |
 *
 * The build copies them into the jar, so it runs from anywhere; --roms DIR
 * reads them from a directory instead.
 */
class Roms private constructor(private val directory: File?) {
    private val images = HashMap<String, ByteArray>()

    val os: ByteArray get() = read(OS)
    val basic: ByteArray get() = read(BASIC)

    /** [name], such as `adfs.rom`, which must be one of [sizes] bytes long (16 KiB by default). */
    fun read(name: String, sizes: Set<Int> = setOf(0x4000)): ByteArray = images.getOrPut(name) {
        val expected = sizes.joinToString(" or ") { "${it / 1024} KiB" }
        val (where, bytes) = if (directory == null) {
            val stream = Roms::class.java.getResourceAsStream(RESOURCES + name)
                ?: throw IOException("The built-in $name is missing from the jar")
            "Built-in $name" to stream.use { it.readBytes() }
        } else {
            val file = File(directory, name)
            if (!file.isFile) throw IOException("Missing ${file.absolutePath}")
            // Check before reading, so a wrong file can't be huge.
            if (file.length() !in sizes.map(Int::toLong)) {
                throw IOException("${file.absolutePath} must be $expected, was ${file.length()} bytes")
            }
            file.absolutePath to file.readBytes()
        }
        if (bytes.size !in sizes) throw IOException("$where must be $expected, was ${bytes.size} bytes")
        bytes
    }

    /** Reads the ROMs [model] needs; throws if one is missing. */
    fun check(model: ElectronModel) {
        os
        basic
        if (model.hasPlus1) read(PLUS1, PLUS1_SIZES)
        if (model.hasPlus3) read(ADFS)
    }

    /** A [model] just switched on, with empty slots and drives. */
    fun newMachine(model: ElectronModel = ElectronModel.DEFAULT): ElectronMachine = ElectronMachine(
        os, basic,
        plus1 = if (model.hasPlus1) Plus1(read(PLUS1, PLUS1_SIZES)) else null,
        plus3 = if (model.hasPlus3) Plus3(read(ADFS)) else null,
    )

    companion object {
        const val OS = "os.rom"
        const val BASIC = "basic.rom"
        const val PLUS1 = "plus1.rom"
        const val ADFS = "adfs.rom"
        private val PLUS1_SIZES = setOf(0x1000, 0x2000)
        private const val RESOURCES = "/elkslop/roms/"

        /**
         * The ROMs in [directory], or the built-in ones if it is null; [model]'s
         * are read now, so a missing one is reported at once.
         */
        fun load(directory: File?, model: ElectronModel = ElectronModel.DEFAULT): Roms =
            Roms(directory).also { it.check(model) }
    }
}

/** The directory the running jar is in; in the packaged app, Elkslop.app/Contents/app. */
fun jarDirectory(): File? =
    runCatching { File(Roms::class.java.protectionDomain.codeSource.location.toURI()).parentFile }.getOrNull()

/** [name] in the current directory if it is there, else [name] beside the jar, where the packaged app keeps its media. */
private fun mediaDirectory(name: String): File {
    val here = File(name)
    if (here.isDirectory) return here.absoluteFile
    val beside = jarDirectory()?.let { File(it, name) }
    return if (beside?.isDirectory == true) beside else here.absoluteFile
}

/** Where Insert Tape starts browsing. */
fun defaultTapeDirectory(): File = mediaDirectory("tapes")

/** Where Insert Disc starts browsing. */
fun defaultDiscDirectory(): File = mediaDirectory("discs")

/** Where Save State As and Load State start: ~/Documents, or home. */
fun defaultStateDirectory(): File {
    val home = File(System.getProperty("user.home"))
    return File(home, "Documents").takeIf { it.isDirectory } ?: home
}

/** Where Save As starts: [directory], unless it is inside the app; then ~/Documents, or home. */
fun saveDirectory(directory: File): File {
    if (!isBundled(directory)) return directory
    val home = File(System.getProperty("user.home"))
    return File(home, "Documents").takeIf { it.isDirectory } ?: home
}

/**
 * True if [file] is inside the jar's directory, which only holds media in the
 * packaged app. Writing to a disc there would change the signed bundle (macOS
 * then calls the app damaged), and fails anyway in /Applications, so such
 * discs are inserted without a backing file.
 */
fun isBundled(file: File): Boolean {
    val app = jarDirectory()?.canonicalFile ?: return false
    return generateSequence(file.canonicalFile) { it.parentFile }.any { it == app }
}

/**
 * Reads a cartridge image for the Plus 1.
 * @throws IOException if it can't be read or isn't 8 to 32 KiB in 8 KiB steps.
 */
fun loadCartridge(file: File): Cartridge = try {
    if (file.length() > 0x8000) throw IOException("${file.name} is ${file.length()} bytes: a cartridge holds at most 32 KiB")
    Cartridge(file.readBytes())
} catch (e: IllegalArgumentException) {
    throw IOException(e.message, e)
}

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

/**
 * Writes [machine]'s last frame to [file] as a PNG, 640 x 512 with each line
 * doubled, as the window shows it at scale 1.
 */
fun saveScreenshot(machine: ElectronMachine, file: File) {
    val width = UlaVideo.WIDTH
    val frame = IntArray(width * UlaVideo.HEIGHT)
    machine.ula.video.copyFrameInto(frame)
    val image = BufferedImage(width, UlaVideo.HEIGHT * 2, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until UlaVideo.HEIGHT) {
        image.setRGB(0, 2 * y, width, 1, frame, y * width, width)
        image.setRGB(0, 2 * y + 1, width, 1, frame, y * width, width)
    }
    file.absoluteFile.parentFile?.mkdirs()
    ImageIO.write(image, "png", file)
}

/**
 * Swing draws its own cross-platform look (Metal) unless told otherwise. Use the
 * host's instead: Aqua on macOS, Windows on Windows, GTK where available. Must run
 * before any component is made; if the host's look fails to load, Metal stays.
 */
fun useSystemLookAndFeel() {
    if (GraphicsEnvironment.isHeadless()) return
    try {
        UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
    } catch (e: Exception) {
        System.err.println("Keeping Swing's own look: ${e.message}")
    }
}

/** Frames the OS needs to start before typing; the window waits as long. */
const val BOOT_FRAMES = 100

/** How long SHIFT is held for SHIFT+BREAK: the OS reads it while it restarts. */
const val SHIFT_BREAK_FRAMES = 25

fun main(args: Array<String>) {
    System.setProperty("apple.awt.application.name", "Elkslop")
    System.setProperty("apple.laf.useScreenMenuBar", "true")
    useSystemLookAndFeel()

    val options = try {
        Options.parse(args)
    } catch (e: IllegalArgumentException) {
        System.err.println(e.message)
        System.err.println(USAGE)
        exitProcess(2)
    }
    val roms = try {
        Roms.load(options.romDirectory, options.model)
    } catch (e: IOException) {
        val message = if (options.romDirectory == null) {
            "${e.message}\n\nThis build is incomplete. Pass --roms DIR with the ROMs for the ${options.model.title}."
        } else {
            "${e.message}\n\nPut the ROMs for the ${options.model.title} in that directory (see --help)."
        }
        System.err.println(message)
        if (!GraphicsEnvironment.isHeadless()) {
            JOptionPane.showMessageDialog(null, message, "Elkslop", JOptionPane.ERROR_MESSAGE)
        }
        exitProcess(1)
    }
    options.disassemble?.let {
        val run = try {
            runHeadless(roms, options)
        } catch (e: IOException) {
            System.err.println("Couldn't load a tape, disc or cartridge:\n${e.message}")
            exitProcess(1)
        }
        val machine = run.machine
        if (options.breakpoints.isNotEmpty()) {
            println(
                if (run.breakpoint != null) "Breakpoint at %04X: %s".format(run.breakpoint, machine.cpu.state().summary)
                else "No breakpoint reached in ${options.screenshotFrames} frames: ${machine.cpu.state().summary}",
            )
        }
        println(disassemble(machine, it, options.origin ?: it.first))
        options.screenshot?.let { file ->
            saveScreenshot(machine, file)
            println("Saved ${file.absolutePath}")
        }
        return
    }
    SwingUtilities.invokeLater { EmulatorWindow(roms, options).show() }
}
