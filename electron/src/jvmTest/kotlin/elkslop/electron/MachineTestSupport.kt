// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

// Driving a machine on the real ROMs from tests: running it, typing, and reading the screen.

/** Writes the last completed frame at 640 x 512, each line doubled, as the window shows it. */
internal fun ElectronMachine.saveFrame(file: File) {
    val image = BufferedImage(UlaVideo.WIDTH, UlaVideo.HEIGHT * 2, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until UlaVideo.HEIGHT) for (x in 0 until UlaVideo.WIDTH) {
        val rgb = ula.video.pixel(x, y)
        image.setRGB(x, y * 2, rgb)
        image.setRGB(x, y * 2 + 1, rgb)
    }
    file.parentFile.mkdirs()
    ImageIO.write(image, "png", file)
}

internal fun ElectronMachine.runForSeconds(seconds: Double) =
    runForTicks((seconds * ElectronClock.TICKS_PER_SECOND).toInt())

internal fun ElectronMachine.type(text: String) {
    for (char in text) {
        val (key, shifted) = KEYS[char] ?: error("No key for '$char'")
        if (shifted) keyboard.press(ElectronKey.SHIFT)
        keyboard.press(key)
        runForSeconds(0.06)
        keyboard.releaseAll()
        runForSeconds(0.06)
    }
}

/** Decodes MODE 6 text by matching character cells against the OS font. */
internal fun ElectronMachine.screenText(): List<String> {
    check(ula.video.mode == 6) { "Expected the boot screen in MODE 6, was ${ula.video.mode}" }
    val glyphs = (0x20..0x7E).associateBy { code ->
        (0 until 8).map { bus.peek(0xC000 + (code - 0x20) * 8 + it) }
    }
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

private val KEYS: Map<Char, Pair<ElectronKey, Boolean>> = buildMap {
    for (c in 'A'..'Z') put(c, ElectronKey.valueOf(c.toString()) to false)
    for (d in '0'..'9') put(d, ElectronKey.valueOf("DIGIT_$d") to false)
    put(' ', ElectronKey.SPACE to false)
    put('\r', ElectronKey.RETURN to false)
    put('*', ElectronKey.COLON to true)
    put('"', ElectronKey.DIGIT_2 to true)
    put(':', ElectronKey.COLON to false)
    put(';', ElectronKey.SEMICOLON to false)
    put('+', ElectronKey.SEMICOLON to true)
    put('=', ElectronKey.MINUS to true)
    put(',', ElectronKey.COMMA to false)
    put('?', ElectronKey.SLASH to true)
    put('&', ElectronKey.DIGIT_6 to true)
    put('%', ElectronKey.DIGIT_5 to true)
    put('$', ElectronKey.DIGIT_4 to true)
    put('(', ElectronKey.DIGIT_8 to true)
    put(')', ElectronKey.DIGIT_9 to true)
    put('.', ElectronKey.PERIOD to false)
    }
