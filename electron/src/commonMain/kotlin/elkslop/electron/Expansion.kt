// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

/**
 * A box on the Electron's expansion connector, such as the [Plus1] or [Plus3].
 *
 * Expansions see every bus cycle. Each keeps its own copy of the ROM select
 * register, latched from writes to `&FE05` whose top four bits are clear, and
 * drives paged ROM reads at `&8000-&BFFF` for the pages it decodes; it also
 * decodes its own registers in FRED (`&FC00-&FCFF`) and JIM (`&FD00-&FDFF`).
 * Where it doesn't drive the bus it returns `&FF`, and the machine ANDs what
 * every expansion returns, as the open-collector bus does. This follows MAME's
 * Electron expansion bus (`src/devices/bus/electron/exp.cpp`).
 */
interface Expansion {
    /** A byte at [address] in `&8000-&BFFF`, with ROM [page] selected; `&FF` if this expansion has no ROM there. */
    fun readPaged(page: Int, address: Int): Int

    /** A register read at [address] in `&FC00-&FDFF`, with its side effects; `&FF` if not decoded. */
    fun readIo(address: Int): Int

    /** A register read for the debugger, with no side effects. */
    fun peekIo(address: Int): Int

    fun writeIo(address: Int, value: Int)

    /** One 2 MHz tick. */
    fun tick() {}

    /** The machine's reset line, which BREAK pulls. */
    fun reset() {}
}
