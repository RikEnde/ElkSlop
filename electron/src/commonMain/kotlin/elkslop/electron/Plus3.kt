// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/**
 * Acorn's Plus 3: a 3.5-inch double-density drive on a WD1770 ([fdc]), with
 * room for a second drive, and ADFS in ROM page 4.
 *
 * The drive control latch is at `&FCC0` (it reads as `&FF`), the 1770's
 * registers at `&FCC4-&FCC7`. Wiring as in MAME's Plus 3
 * (`src/devices/bus/electron/plus3.cpp`).
 */
class Plus3(adfsRom: ByteArray) : Expansion {
    private val rom = adfsRom.copyOf()

    init {
        require(rom.size == 0x4000) { "The ADFS ROM must be 16 KiB" }
    }

    val fdc = Wd1770()

    override fun readPaged(page: Int, address: Int): Int =
        if (page == ADFS_PAGE) rom[address and 0x3FFF].toInt() and 0xFF else 0xFF

    override fun readIo(address: Int): Int = when (address) {
        in FDC until FDC + 4 -> fdc.read(address - FDC)
        else -> 0xFF
    }

    override fun peekIo(address: Int): Int = when (address) {
        in FDC until FDC + 4 -> fdc.peek(address - FDC)
        else -> 0xFF
    }

    override fun writeIo(address: Int, value: Int) {
        when (address) {
            CONTROL -> fdc.writeControl(value)
            in FDC until FDC + 4 -> fdc.write(address - FDC, value)
        }
    }

    internal fun save(out: StateWriter) = fdc.save(out)

    internal fun restore(input: StateReader) = fdc.restore(input)

    override fun tick() = fdc.tick()

    override fun reset() = fdc.reset()

    companion object {
        const val CONTROL = 0xFCC0
        const val FDC = 0xFCC4
        const val ADFS_PAGE = 4
    }
}
