// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.ElectronMachine
import elkslop.electron.UlaVideo
import elkslop.host.Options
import elkslop.host.Roms
import elkslop.host.USAGE
import elkslop.host.disassemble
import elkslop.host.runHeadless
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import javax.swing.JOptionPane
import javax.swing.SwingUtilities
import javax.swing.UIManager
import kotlin.system.exitProcess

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
