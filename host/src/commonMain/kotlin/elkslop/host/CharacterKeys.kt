// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.host

import elkslop.electron.ElectronKey

/**
 * Which Electron keys type a character. [TextTyper] uses it for pasted text, and
 * a front end for the Natural keyboard layout.
 */
object CharacterKeys {
    /** A key to press for a typed character, with any modifier it needs. */
    data class Stroke(val key: ElectronKey, val shift: Boolean, val control: Boolean = false)

    private val unshifted = mapOf(
        ' ' to ElectronKey.SPACE, '\n' to ElectronKey.RETURN, '\r' to ElectronKey.RETURN,
        '-' to ElectronKey.MINUS, ':' to ElectronKey.COLON, ';' to ElectronKey.SEMICOLON,
        ',' to ElectronKey.COMMA, '.' to ElectronKey.PERIOD, '/' to ElectronKey.SLASH,
    )
    private val shifted = mapOf(
        '!' to ElectronKey.DIGIT_1, '"' to ElectronKey.DIGIT_2, '#' to ElectronKey.DIGIT_3,
        '$' to ElectronKey.DIGIT_4, '%' to ElectronKey.DIGIT_5, '&' to ElectronKey.DIGIT_6,
        '\'' to ElectronKey.DIGIT_7, '(' to ElectronKey.DIGIT_8, ')' to ElectronKey.DIGIT_9,
        '@' to ElectronKey.DIGIT_0, '=' to ElectronKey.MINUS, '*' to ElectronKey.COLON,
        '+' to ElectronKey.SEMICOLON, '<' to ElectronKey.COMMA, '>' to ElectronKey.PERIOD,
        '?' to ElectronKey.SLASH, '^' to ElectronKey.LEFT, '|' to ElectronKey.RIGHT,
        '_' to ElectronKey.DOWN, '£' to ElectronKey.UP, '[' to ElectronKey.COPY,
    )
    private val controlled = mapOf(
        '~' to ElectronKey.LEFT, '\\' to ElectronKey.RIGHT, '{' to ElectronKey.UP,
        '}' to ElectronKey.DOWN, ']' to ElectronKey.COPY,
    )

    /**
     * Stroke for [char], or null if the Electron cannot type it.
     * With CAPS LK on, unshifted letters are capitals and Shift gives lower case.
     */
    fun forCharacter(char: Char, capsLock: Boolean): Stroke? {
        if (char in 'A'..'Z') return Stroke(ElectronKey.valueOf(char.toString()), shift = !capsLock)
        if (char in 'a'..'z') return Stroke(ElectronKey.valueOf(char.uppercase()), shift = capsLock)
        if (char in '0'..'9') return Stroke(ElectronKey.valueOf("DIGIT_$char"), shift = false)
        unshifted[char]?.let { return Stroke(it, shift = false) }
        shifted[char]?.let { return Stroke(it, shift = true) }
        controlled[char]?.let { return Stroke(it, shift = false, control = true) }
        return null
    }

    /**
     * Stroke for a [char] the host's keyboard produced, or null if the Electron
     * can't type it. [composed] means Option or AltGr helped to make it, so FUNC
     * must not reach the Electron.
     */
    fun naturalStroke(char: Char, composed: Boolean = false): NaturalStroke? {
        val stroke = forCharacter(char, capsLock = true) ?: return null
        return NaturalStroke(stroke.key, stroke.shift, stroke.control, if (composed) false else null)
    }
}

/**
 * A key press in the Natural layout. A null modifier follows what the host
 * is holding; true or false overrides it while the key is down.
 */
data class NaturalStroke(
    val key: ElectronKey,
    val shift: Boolean? = null,
    val control: Boolean? = null,
    val func: Boolean? = null,
)
