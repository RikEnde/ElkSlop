// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/**
 * Acorn's Plus 1: two ROM cartridge slots, an analogue port for two
 * joysticks, and a Centronics printer port, with the Expansion ROM that
 * drives them in ROM page 12.
 *
 * - Pages 0 and 1 are the cartridge in the rear slot ([cartridges] 1), pages 2
 *   and 3 the one in the front slot ([cartridges] 0), so the front one comes
 *   first when the OS looks for a language or a boot ROM.
 * - `&FC70`: writing starts a conversion on the ADC0844, reading gives the result.
 * - `&FC71`: writing sends a byte to the printer.
 * - `&FC72`: status. Bit 7 is the printer's BUSY line, bit 6 low when a
 *   conversion has ended, bits 4 and 5 the fire buttons of joysticks 1 and 2,
 *   low while pressed.
 *
 * The ADC0844's single-ended channels 1-4 (written as 4-7) are joystick 1's
 * X and Y, then joystick 2's; a conversion takes 40 µs. Its differential modes
 * work too, though nothing uses them.
 *
 * Registers and wiring follow MAME's Plus 1 (`src/devices/bus/electron/plus1.cpp`)
 * and ADC0844 (`src/devices/machine/adc0844.cpp`).
 */
class Plus1(expansionRom: ByteArray) : Expansion {
    private val rom: ByteArray

    init {
        require(expansionRom.size == 0x1000 || expansionRom.size == 0x2000) { "The Plus 1 Expansion ROM must be 4 or 8 KiB" }
        // A 4 KiB ROM appears twice in its 8 KiB socket, and that twice more in the page.
        rom = ByteArray(0x2000) { expansionRom[it % expansionRom.size] }
    }

    /** The front slot (`[0]`, pages 2 and 3) and the rear slot (`[1]`, pages 0 and 1). */
    val cartridges = arrayOfNulls<Cartridge>(2)

    /** The two joysticks on the analogue port. */
    val joysticks = arrayOf(Joystick(), Joystick())

    /** Receives each byte sent to the printer port; null if no printer is attached. */
    var printer: ((Int) -> Unit)? = null

    private var channel = 0x0F
    private var result = 0
    private var conversionTicks = 0
    private var endOfConversion = true

    override fun readPaged(page: Int, address: Int): Int = when (page) {
        0, 1 -> cartridges[1]?.read(page, address) ?: 0xFF
        2, 3 -> cartridges[0]?.read(page, address) ?: 0xFF
        12 -> rom[address and 0x1FFF].toInt() and 0xFF
        else -> 0xFF
    }

    override fun readIo(address: Int): Int {
        if (address == ADC) endOfConversion = false
        return peekIo(address)
    }

    override fun peekIo(address: Int): Int = when (address) {
        ADC -> result
        STATUS -> {
            var status = 0x0F or BUTTONS
            if (joysticks[0].fire) status = status and 0x10.inv()
            if (joysticks[1].fire) status = status and 0x20.inv()
            if (!endOfConversion) status = status or 0x40
            status
        }
        else -> 0xFF
    }

    override fun writeIo(address: Int, value: Int) {
        when (address) {
            ADC -> {
                channel = value and 0x0F
                endOfConversion = false
                conversionTicks = CONVERSION_TICKS
            }
            PRINTER -> printer?.invoke(value and 0xFF)
        }
    }

    /**
     * The ADC's state. Cartridges are media, saved apart ([Cartridge.image]);
     * the joysticks follow the host's controls, so they are left alone.
     */
    internal fun save(out: StateWriter) {
        out.int(channel)
        out.int(result)
        out.int(conversionTicks)
        out.boolean(endOfConversion)
    }

    internal fun restore(input: StateReader) {
        channel = input.int(0..0x0F)
        result = input.int(0..0xFF)
        conversionTicks = input.int(0..CONVERSION_TICKS)
        endOfConversion = input.boolean()
    }

    override fun tick() {
        if (conversionTicks > 0 && --conversionTicks == 0) {
            result = convert(channel)
            endOfConversion = true
        }
    }

    /** What the ADC0844 reads for [channel]: single-ended 4-7, or the differences between pairs. */
    private fun convert(channel: Int): Int {
        fun input(n: Int) = when (n) {
            1 -> joysticks[0].x
            2 -> joysticks[0].y
            3 -> joysticks[1].x
            else -> joysticks[1].y
        }
        fun difference(plus: Int, minus: Int) = (0xFF - (input(minus) - input(plus))).coerceIn(0, 0xFF)
        return when (channel) {
            0x0, 0x8 -> difference(1, 2)
            0x1, 0x9 -> difference(2, 1)
            0x2, 0xA -> difference(3, 4)
            0x3, 0xB -> difference(4, 3)
            0x4, 0x5, 0x6, 0x7 -> input(channel - 3)
            0xC -> difference(1, 4)
            0xD -> difference(2, 4)
            0xE -> difference(3, 4)
            else -> 0
        }
    }

    /**
     * A joystick: [x] and [y] from 0 to 255, 255 being full left and full up as
     * on Acorn's joysticks, 128 centred; and its fire button.
     */
    class Joystick {
        var x: Int = CENTRE
            set(value) { field = value.coerceIn(0, 0xFF) }
        var y: Int = CENTRE
            set(value) { field = value.coerceIn(0, 0xFF) }
        var fire: Boolean = false

        companion object {
            const val CENTRE = 0x80
        }
    }

    companion object {
        const val ADC = 0xFC70
        const val PRINTER = 0xFC71
        const val STATUS = 0xFC72
        private const val BUTTONS = 0x30
        private const val CONVERSION_TICKS = 40 * ElectronClock.TICKS_PER_SECOND / 1_000_000
    }
}

/**
 * A ROM cartridge for the Plus 1: up to two 16 KiB ROMs, the first in the
 * slot's even page and the second in its odd page. An image is the ROMs one
 * after the other, in 8 KiB steps up to 32 KiB; an 8 KiB ROM fills its 16 KiB
 * page twice, as it would in a 16 KiB socket.
 */
class Cartridge(image: ByteArray) {
    private val roms: Array<ByteArray?>

    /** The image it was made from. */
    val image: ByteArray = image.copyOf()
        get() = field.copyOf()

    init {
        require(image.isNotEmpty() && image.size % 0x2000 == 0 && image.size <= 0x8000) {
            "A cartridge image is 8, 16, 24 or 32 KiB, was ${image.size} bytes"
        }
        roms = Array(2) { half ->
            val start = half * 0x4000
            val length = (image.size - start).coerceAtMost(0x4000)
            if (length <= 0) null else ByteArray(0x4000) { image[start + it % length] }
        }
    }

    /** The byte at [address] in ROM [page]; `&FF` if the cartridge has no ROM in that page. */
    fun read(page: Int, address: Int): Int = roms[page and 1]?.get(address and 0x3FFF)?.toInt()?.and(0xFF) ?: 0xFF

    /** The title in the ROM header, for menus. */
    val title: String
        get() {
            val rom = roms[0] ?: roms[1] ?: return ""
            return (9 until 0x4000).asSequence().map { rom[it].toInt() and 0xFF }.takeWhile { it in 0x20..0x7E }
                .map { it.toChar() }.joinToString("")
        }
}
