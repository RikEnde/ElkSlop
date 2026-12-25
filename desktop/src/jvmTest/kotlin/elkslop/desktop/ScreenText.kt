// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.ElectronMachine

/** MODE 6 text decoded by matching cells against the OS font at &C000. */
internal fun ElectronMachine.screenText(): List<String> {
    val glyphs = (0x20..0x7E).associateBy { code -> (0 until 8).map { bus.peek(0xC000 + (code - 0x20) * 8 + it) } }
    return (0 until 25).map { row ->
        (0 until 40).map { column ->
            val cell = (0 until 8).map { line ->
                var address = ula.video.screenStart + row * 320 + column * 8 + line
                if (address >= 0x8000) address -= 0x2000
                ram[address].toInt() and 0xFF
            }
            glyphs[cell]?.toChar() ?: '?'
        }.joinToString("").trimEnd()
    }
}
