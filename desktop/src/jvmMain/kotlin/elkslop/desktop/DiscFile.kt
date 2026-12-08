// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.Disc
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * ADFS disc images on disk. An `.adl` file is double-sided (ADFS L); anything
 * else, usually `.adf`, is single-sided (ADFS S or M). Adapted from Beebslop's.
 */
object DiscFile {
    fun sides(file: File): Int = if (file.extension.equals("adl", ignoreCase = true)) 2 else 1

    /**
     * Reads an image. A file the host won't let us write is inserted write-protected.
     * @throws IOException if the file can't be read or isn't a disc image.
     */
    fun load(file: File): Disc {
        if (file.length() > Disc.TRACKS * 2L * Disc.TRACK_BYTES) throw IOException("${file.name} is too big for a disc image")
        val disc = try {
            Disc.parse(file.readBytes(), sides(file))
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message, e)
        }
        disc.writeProtected = !file.canWrite()
        return disc
    }

    /**
     * Writes [disc] to [file], replacing the file in one step.
     * @throws IOException if the file's extension doesn't match the disc's sides.
     */
    fun save(disc: Disc, file: File) {
        if (sides(file) != disc.sides) {
            throw IOException(if (disc.sides == 2) "A double-sided disc must be saved as .adl" else "A single-sided disc can't be saved as .adl")
        }
        val target = file.absoluteFile
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, ".${target.name}.tmp")
        temporary.writeBytes(disc.toImage())
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
