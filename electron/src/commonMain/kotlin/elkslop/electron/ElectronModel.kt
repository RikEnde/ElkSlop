// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

/**
 * The Electron as it could be bought and expanded. Acorn made two expansions
 * for it: the [Plus1] (cartridges, joysticks and a printer port) and the
 * [Plus3] (a disc drive and ADFS). They could be used alone or together:
 *
 * | Model | Adds | ROMs |
 * |---|---|---|
 * | Electron | | OS 1.00, BASIC II |
 * | Plus 1 | 2 cartridge slots, 2 joysticks, printer | Expansion 1.00 in page 12 |
 * | Plus 3 | WD1770 and a 3.5" drive | ADFS 1.00 in page 4 |
 * | Plus 1 + Plus 3 | both | both |
 */
enum class ElectronModel(val title: String, val hasPlus1: Boolean, val hasPlus3: Boolean) {
    ELECTRON("Electron", false, false),
    PLUS_1("Electron + Plus 1", true, false),
    PLUS_3("Electron + Plus 3", false, true),
    PLUS_1_PLUS_3("Electron + Plus 1 + Plus 3", true, true),
    ;

    /** A short name for the command line, such as `plus1`. */
    val shortName: String get() = when (this) {
        ELECTRON -> "electron"
        PLUS_1 -> "plus1"
        PLUS_3 -> "plus3"
        PLUS_1_PLUS_3 -> "plus1+3"
    }

    /** This model with a Plus 1 and/or a Plus 3 added; expansions it has stay. */
    fun adding(plus1: Boolean = false, plus3: Boolean = false): ElectronModel =
        entries.first { it.hasPlus1 == (hasPlus1 || plus1) && it.hasPlus3 == (hasPlus3 || plus3) }

    companion object {
        val DEFAULT = ELECTRON

        /**
         * The model called [name], ignoring case, spaces and `-`: `electron`,
         * `plus1` or `+1`, `plus3` or `+3`, and `plus1+3`, `plus1+plus3` or `+1+3`;
         * or null.
         */
        fun named(name: String): ElectronModel? {
            val key = name.lowercase().replace(" ", "").replace("-", "").replace("plus", "+").replace("++", "+")
                .removePrefix("electron").ifEmpty { return ELECTRON }
            return when (key) {
                "+1" -> PLUS_1
                "+3" -> PLUS_3
                "+1+3", "+3+1" -> PLUS_1_PLUS_3
                else -> null
            }
        }
    }
}
