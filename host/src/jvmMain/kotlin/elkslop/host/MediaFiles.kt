// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.electron.Cartridge
import java.io.File
import java.io.IOException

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
