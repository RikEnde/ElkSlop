// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExpansionTest {
    // ------------------------------------------------------------ models

    @Test
    fun addingAnExpansionKeepsTheOther() {
        assertEquals(ElectronModel.PLUS_1, ElectronModel.ELECTRON.adding(plus1 = true))
        assertEquals(ElectronModel.PLUS_3, ElectronModel.ELECTRON.adding(plus3 = true))
        assertEquals(ElectronModel.PLUS_1_PLUS_3, ElectronModel.PLUS_3.adding(plus1 = true))
        assertEquals(ElectronModel.PLUS_1_PLUS_3, ElectronModel.PLUS_1.adding(plus3 = true))
        assertEquals(ElectronModel.PLUS_1, ElectronModel.PLUS_1.adding(plus1 = true))
    }

    // ------------------------------------------------------------ discs

    @Test
    fun imagesBecomeAdfsDiscs() {
        val small = Disc.parse(ByteArray(40 * Disc.TRACK_BYTES), 1)
        assertEquals(40, small.trackCount)
        assertTrue(small.track(0, 40)!!.sectors.isEmpty(), "ADFS S has 40 tracks")
        val medium = Disc.parse(ByteArray(41 * Disc.TRACK_BYTES), 1)
        assertEquals(80, medium.trackCount)
        assertEquals(16, medium.track(0, 79)!!.sectors.size)
        assertTrue(medium.track(0, 0)!!.doubleDensity)
        assertFailsWith<IllegalArgumentException> { Disc.parse(ByteArray(80 * Disc.TRACK_BYTES + 1), 1) }
        assertFailsWith<IllegalArgumentException> { Disc.parse(ByteArray(10), 1) }
    }

    @Test
    fun adlImagesAlternateSides() {
        val image = ByteArray(80 * 2 * Disc.TRACK_BYTES)
        image[Disc.TRACK_BYTES] = 7 // The second track in the file: track 0 of side 1.
        image[2 * Disc.TRACK_BYTES] = 9 // The third: track 1 of side 0.
        val disc = Disc.parse(image, 2)
        assertEquals(7, disc.sector(1, 0, 0)!!.data[0].toInt())
        assertEquals(9, disc.sector(0, 1, 0)!!.data[0].toInt())
        assertContentEquals(image, disc.toImage())
    }

    @Test
    fun blankDiscsHaveAValidFreeSpaceMap() {
        for (sides in 1..2) {
            val image = Disc.blank(sides).toImage()
            assertEquals(80 * sides * Disc.TRACK_BYTES, image.size)
            for (sector in 0..1) {
                assertEquals(Disc.mapChecksum(image, sector * Disc.SECTOR_SIZE), image[sector * Disc.SECTOR_SIZE + 0xFF].toInt() and 0xFF)
            }
            val total = (image[0xFC].toInt() and 0xFF) or ((image[0xFD].toInt() and 0xFF) shl 8)
            assertEquals(80 * 16 * sides, total)
            val root = 2 * Disc.SECTOR_SIZE
            assertEquals("Hugo", (1..4).map { image[root + it].toInt().toChar() }.joinToString(""))
        }
    }

    @Test
    fun mapChecksumMatchesAdfs() {
        // Sector 0 of the Welcome disc's free space map, as ADFS wrote it.
        val sector = ByteArray(Disc.SECTOR_SIZE)
        sector[0] = 0xF6.toByte(); sector[1] = 0x02
        sector[0xFD] = 0x05
        assertEquals(0xFD, Disc.mapChecksum(sector, 0))
    }

    // ------------------------------------------------------------ the 1770

    private fun fdcWith(disc: Disc, control: Int = 0x21): Wd1770 =
        Wd1770().also {
            it.drives[0].disc = disc
            it.writeControl(control) // Drive 0, side 0, double density, out of reset.
        }

    /** Runs until DRQ or the end of the command, taking each data byte; the bytes read. */
    private fun Wd1770.readAll(limit: Int = 4 * Wd1770.REVOLUTION * 8): List<Int> {
        val bytes = mutableListOf<Int>()
        repeat(limit) {
            tick()
            val status = peek(0)
            if (status and 0x02 != 0) bytes += read(3)
            if (status and 0x01 == 0) return bytes
        }
        error("The command didn't finish")
    }

    @Test
    fun readsASectorAtDoubleDensity() {
        val image = ByteArray(80 * Disc.TRACK_BYTES)
        for (i in 0 until Disc.SECTOR_SIZE) image[3 * Disc.TRACK_BYTES + 5 * Disc.SECTOR_SIZE + i] = i.toByte()
        val fdc = fdcWith(Disc.parse(image, 1))
        fdc.write(1, 0)
        fdc.write(3, 3)
        fdc.write(0, 0x10) // Seek to track 3.
        fdc.readAll()
        fdc.write(2, 5)
        fdc.write(0, 0x80) // Read sector 5.
        assertEquals((0 until 256).toList(), fdc.readAll())
        assertEquals(0, fdc.peek(0) and 0x1C, "no errors")
    }

    @Test
    fun aDoubleDensityDiscCantBeReadAtSingle() {
        val fdc = fdcWith(Disc.blank(1), control = 0x29) // Single density.
        fdc.write(2, 0)
        fdc.write(0, 0x80)
        fdc.readAll()
        assertEquals(0x10, fdc.peek(0) and 0x10, "record not found")
    }

    @Test
    fun formatsATrackAtDoubleDensity() {
        val disc = Disc.blank(1)
        val fdc = fdcWith(disc)
        // One sector, numbered 9, of 256 bytes of &AA, as a format program writes it.
        val track = buildList {
            repeat(60) { add(0x4E) }
            repeat(12) { add(0x00) }; repeat(3) { add(0xF5) }; add(0xFE)
            add(0); add(0); add(9); add(1); add(0xF7)
            repeat(22) { add(0x4E) }
            repeat(12) { add(0x00) }; repeat(3) { add(0xF5) }; add(0xFB)
            repeat(256) { add(0xAA) }
            add(0xF7)
        }
        fdc.write(0, 0xF0) // Write Track.
        var position = 0
        repeat(12 * Wd1770.REVOLUTION) {
            fdc.tick()
            val status = fdc.peek(0)
            if (status and 0x02 != 0) fdc.write(3, track.getOrElse(position++) { 0x4E })
            if (status and 0x01 == 0) return@repeat
        }
        val sectors = disc.track(0, 0)!!.sectors
        assertEquals(listOf(9), sectors.map { it.number })
        assertTrue(sectors[0].data.all { it == 0xAA.toByte() })
    }

    @Test
    fun theLatchResetsTheController() {
        val fdc = fdcWith(Disc.blank(1))
        fdc.write(1, 40)
        fdc.writeControl(0x01) // Bit 5 low: reset.
        assertEquals(0, fdc.peek(1))
    }

    // ------------------------------------------------------------ the Plus 1

    @Test
    fun plus1ConvertsJoystickPositions() {
        val plus1 = Plus1(ByteArray(0x1000))
        plus1.joysticks[1].y = 200
        plus1.writeIo(Plus1.ADC, 0x07) // Channel 4: joystick 2's Y.
        assertEquals(0x40, plus1.peekIo(Plus1.STATUS) and 0x40, "converting")
        repeat(80) { plus1.tick() }
        assertEquals(0, plus1.peekIo(Plus1.STATUS) and 0x40, "done")
        assertEquals(200, plus1.readIo(Plus1.ADC))
        assertEquals(0x40, plus1.peekIo(Plus1.STATUS) and 0x40, "reading clears end of conversion")
    }

    @Test
    fun plus1StatusShowsTheFireButtons() {
        val plus1 = Plus1(ByteArray(0x1000))
        assertEquals(0x3F, plus1.peekIo(Plus1.STATUS))
        plus1.joysticks[0].fire = true
        assertEquals(0x2F, plus1.peekIo(Plus1.STATUS))
        plus1.joysticks[1].fire = true
        assertEquals(0x0F, plus1.peekIo(Plus1.STATUS))
    }

    @Test
    fun plus1MapsItsRomAndCartridges() {
        val rom = ByteArray(0x1000) { it.toByte() }
        val plus1 = Plus1(rom)
        assertEquals(0x34, plus1.readPaged(12, 0x8034))
        assertEquals(0x34, plus1.readPaged(12, 0x9034), "4 KiB repeats through the page")
        assertEquals(0xFF, plus1.readPaged(2, 0x8000))
        plus1.cartridges[0] = Cartridge(ByteArray(0x2000) { 1 })
        plus1.cartridges[1] = Cartridge(ByteArray(0x8000) { if (it < 0x4000) 2 else 3 })
        assertEquals(1, plus1.readPaged(2, 0xA000), "8 KiB fills its page twice")
        assertEquals(0xFF, plus1.readPaged(3, 0x8000), "a 16 KiB image leaves the odd page empty")
        assertEquals(2, plus1.readPaged(0, 0x8000))
        assertEquals(3, plus1.readPaged(1, 0x8000))
        assertFailsWith<IllegalArgumentException> { Cartridge(ByteArray(0x1000)) }
    }

    @Test
    fun cartridgeTitleComesFromItsHeader() {
        val rom = ByteArray(0x4000)
        "Hopper".forEachIndexed { i, c -> rom[9 + i] = c.code.toByte() }
        assertEquals("Hopper", Cartridge(rom).title)
    }

    // ------------------------------------------------------------ the bus

    @Test
    fun expansionsLatchRomSelectWritesWithTheTopBitsClear() {
        val machine = ElectronMachine(ByteArray(0x4000), ByteArray(0x4000), plus3 = Plus3(ByteArray(0x4000) { 0x55 }))
        machine.bus.write(0xFE05, 0x0C)
        machine.bus.write(0xFE05, 0x04)
        assertEquals(4, machine.bus.expansionPage)
        assertEquals(0x55, machine.bus.peek(0x8000))
        machine.bus.write(0xFE05, 0x2C) // Interrupt clear bits set: not a page select for expansions.
        assertEquals(4, machine.bus.expansionPage)
    }

    @Test
    fun modelsAreNamedForTheCommandLine() {
        assertEquals(ElectronModel.ELECTRON, ElectronModel.named("Electron"))
        assertEquals(ElectronModel.PLUS_1, ElectronModel.named("plus1"))
        assertEquals(ElectronModel.PLUS_3, ElectronModel.named("+3"))
        assertEquals(ElectronModel.PLUS_1_PLUS_3, ElectronModel.named("Plus 1 + Plus 3"))
        assertEquals(ElectronModel.PLUS_1_PLUS_3, ElectronModel.named("plus1+3"))
        assertNull(ElectronModel.named("plus2"))
        for (model in ElectronModel.entries) assertEquals(model, ElectronModel.named(model.shortName))
    }
}
