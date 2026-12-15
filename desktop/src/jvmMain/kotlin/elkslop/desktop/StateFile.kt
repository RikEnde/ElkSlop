// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.ElectronSnapshot
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Save states on disk: an [ElectronSnapshot], gzipped. The one Elkslop saves
 * on quitting and resumes from is [resumeFile]; others are named by the user.
 */
object StateFile {
    const val EXTENSION = "elkstate"

    /** The largest file read: a full machine with two double-sided discs and a long tape fits easily. */
    private const val MAX_BYTES = 64L shl 20

    /**
     * Where the state to resume from is kept: the usual place for an app's
     * own files on each system.
     */
    fun resumeFile(): File {
        val home = File(System.getProperty("user.home"))
        val os = System.getProperty("os.name").lowercase()
        val directory = when {
            os.startsWith("mac") -> File(home, "Library/Application Support/Elkslop")
            os.startsWith("windows") -> File(System.getenv("APPDATA")?.let(::File) ?: home, "Elkslop")
            else -> File(System.getenv("XDG_STATE_HOME")?.let(::File) ?: File(home, ".local/state"), "elkslop")
        }
        return File(directory, "resume.$EXTENSION")
    }

    /** @throws IOException if it can't be read or isn't a save state this version can resume. */
    fun load(file: File): ElectronSnapshot {
        if (file.length() > MAX_BYTES) throw IOException("${file.name} is too big for a save state")
        val bytes = try {
            GZIPInputStream(file.inputStream()).use { it.readBytes() }
        } catch (e: java.util.zip.ZipException) {
            throw IOException("${file.name} is not an Elkslop save state", e)
        }
        return try {
            ElectronSnapshot.parse(bytes)
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message, e)
        }
    }

    /** Writes [snapshot] to [file], replacing the file only once it is all written. */
    fun save(snapshot: ElectronSnapshot, file: File) {
        val target = file.absoluteFile
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, ".${target.name}.tmp")
        GZIPOutputStream(temporary.outputStream()).use { it.write(snapshot.toBytes()) }
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
