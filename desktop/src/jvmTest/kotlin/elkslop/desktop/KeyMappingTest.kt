// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.desktop

import elkslop.electron.ElectronKey
import elkslop.host.NaturalStroke
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeyMappingTest {
    @Test
    fun symbolsOverrideTheHostModifiers() {
        assertEquals(
            NaturalStroke(ElectronKey.MINUS, shift = true, control = false),
            stroke(KeyEvent.VK_EQUALS, '='),
        )
        assertEquals(
            NaturalStroke(ElectronKey.COLON, shift = false, control = false),
            stroke(KeyEvent.VK_SEMICOLON, ':'),
        )
        assertEquals(
            NaturalStroke(ElectronKey.COPY, shift = false, control = true),
            stroke(KeyEvent.VK_CLOSE_BRACKET, ']'),
        )
    }

    @Test
    fun lettersAndControlKeysFollowTheHostModifiers() {
        assertEquals(NaturalStroke(ElectronKey.A), stroke(KeyEvent.VK_A, 'a'))
        assertEquals(NaturalStroke(ElectronKey.A), stroke(KeyEvent.VK_A, 'A'))
        assertEquals(NaturalStroke(ElectronKey.G), stroke(KeyEvent.VK_G, '\u0007', control = true))
        assertEquals(NaturalStroke(ElectronKey.RETURN), stroke(KeyEvent.VK_ENTER, '\n'))
        assertEquals(NaturalStroke(ElectronKey.DIGIT_1), stroke(KeyEvent.VK_1, '1', alt = true))
    }

    @Test
    fun optionComposedSymbolsDropFuncButOptionLettersKeepIt() {
        // German Mac layout: Option+5 is [. US Mac layout: Option+A is å.
        assertEquals(
            NaturalStroke(ElectronKey.COPY, shift = true, control = false, func = false),
            stroke(KeyEvent.VK_5, '[', alt = true),
        )
        assertEquals(NaturalStroke(ElectronKey.A), stroke(KeyEvent.VK_A, 'å', alt = true))
    }

    @Test
    fun charactersTheElectronLacksDoNothing() {
        assertNull(stroke(KeyEvent.VK_2, 'é'))
        assertNull(stroke(KeyEvent.VK_BACK_QUOTE, '`'))
        assertNull(stroke(KeyEvent.VK_OPEN_BRACKET, '\u001B', control = true))
    }

    @Test
    fun deadKeysTypeTheirSymbolAndAccentedLettersTheirKey() {
        assertEquals(ElectronKey.LEFT, stroke(KeyEvent.VK_DEAD_CIRCUMFLEX, KeyEvent.CHAR_UNDEFINED)?.key)
        assertEquals(NaturalStroke(ElectronKey.E), stroke(KeyEvent.VK_E, 'é'))
    }

    private fun stroke(keyCode: Int, char: Char, control: Boolean = false, alt: Boolean = false) =
        KeyMapping.naturalStroke(keyCode, char, control, alt)
}
