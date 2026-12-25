// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.electron.ElectronMachine
import elkslop.electron.ElectronModel
import elkslop.electron.Plus1
import elkslop.electron.Plus3
import java.io.File
import java.io.IOException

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
