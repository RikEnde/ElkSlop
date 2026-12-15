// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/**
 * A floppy disc as the WD1770 sees it: on each side, tracks of sectors, each
 * with an ID field (track, head, sector number and size code) and its data, at
 * a position on the track. This is the level the controller works at, so a disc
 * formatted with unusual IDs or sizes behaves as it would on a real drive. Flux
 * and CRCs are not modelled: every sector reads back without error.
 *
 * Each track is recorded at one density. The Plus 3's ADFS uses double density
 * (MFM): 16 sectors of 256 bytes, numbered 0-15. A track written at single
 * density (FM) can't be read at double, and the other way round.
 *
 * Disc images are ADFS sector dumps. An `.adf` holds one side, track after
 * track: 40 tracks for ADFS S (160 KiB), 80 for ADFS M (320 KiB). An `.adl` holds
 * both sides of an ADFS L disc (640 KiB), alternating a track of side 0 with the
 * same track of side 1. A short image is padded with zeros. [toImage] writes
 * the standard sectors back, so a disc formatted another way can't be saved
 * as an image.
 *
 * Adapted from Beebslop's `Disc.kt`, which models single-density DFS discs.
 */
class Disc private constructor(val sides: Int, val trackCount: Int, private val tracks: Array<Array<Track>>) {
    /** Set by the user; the drive's sensor reports it and writes fail. */
    var writeProtected: Boolean = false

    /** Counts writes, so the host can tell when to save the image. */
    var changes: Long = 0
        private set

    fun track(side: Int, track: Int): Track? = tracks.getOrNull(side)?.getOrNull(track)

    /** The first sector with this ID on a track, for tests and tools. */
    fun sector(side: Int, track: Int, sector: Int): Sector? =
        track(side, track)?.sectors?.firstOrNull { it.track == track && it.number == sector }

    internal fun changed() { changes++ }

    /** Replaces a track's sectors, as Write Track does. */
    internal fun format(side: Int, track: Int, sectors: List<Sector>, doubleDensity: Boolean) {
        if (side !in 0 until sides || track !in 0 until TRACKS) return
        tracks[side][track] = Track(sectors.sortedBy { it.position }, doubleDensity)
        changed()
    }

    /**
     * The standard ADFS sectors as an `.adf` (one side) or `.adl` (two) image,
     * of [trackCount] tracks. Missing sectors read as zeros.
     */
    fun toImage(): ByteArray {
        val out = ByteArray(trackCount * sides * TRACK_BYTES)
        for (t in 0 until trackCount) for (side in 0 until sides) for (s in 0 until SECTORS) {
            val data = sector(side, t, s)?.takeIf { track(side, t)?.doubleDensity == true }?.data ?: continue
            data.copyInto(out, ((t * sides + side) * SECTORS + s) * SECTOR_SIZE, 0, minOf(data.size, SECTOR_SIZE))
        }
        return out
    }

    /** Writes the whole disc, sector by sector, for [restoreState]; [changes] restarts from 0. */
    fun saveState(out: StateWriter) {
        out.int(sides)
        out.int(trackCount)
        out.boolean(writeProtected)
        for (side in tracks) for (track in side) {
            out.boolean(track.doubleDensity)
            out.int(track.sectors.size)
            for (sector in track.sectors) {
                out.int(sector.track)
                out.int(sector.head)
                out.int(sector.number)
                out.int(sector.sizeCode)
                out.int(sector.position)
                out.bytes(sector.data)
            }
        }
    }

    /** One track: its sectors in the order they pass the head, and the density they were written at. */
    class Track(val sectors: List<Sector>, val doubleDensity: Boolean)

    /**
     * A sector. [position] is where its ID field starts, in bytes at its
     * track's density from the index hole; its data follows [dataOffset] bytes later.
     */
    class Sector(val track: Int, val head: Int, val number: Int, val sizeCode: Int, val position: Int, val data: ByteArray)

    companion object {
        const val TRACKS = 80
        const val SECTORS = 16
        const val SECTOR_SIZE = 256
        const val TRACK_BYTES = SECTORS * SECTOR_SIZE

        /** An ADFS S disc: 40 tracks on one side. */
        const val SMALL_TRACKS = 40

        /** Bytes on a track at 300 rpm: 125 kbit/s single density (FM), 250 kbit/s double (MFM). */
        const val FM_TRACK_BYTES = 3125
        const val MFM_TRACK_BYTES = 6250

        /**
         * From the start of an ID field to the first data byte: ID and CRC, gap
         * 2, the sync bytes and the data mark.
         */
        fun dataOffset(doubleDensity: Boolean) = if (doubleDensity) 4 + 2 + 22 + 12 + 3 + 1 else 4 + 2 + 11 + 6 + 1

        /** Sync bytes and the address mark before an ID field. */
        internal fun idMark(doubleDensity: Boolean) = if (doubleDensity) 12 + 3 + 1 else 6 + 1

        // ADFS's gaps at double density: gap 1 before sector 0, gap 3 after each sector.
        private const val GAP1 = 60
        private const val GAP3 = 57

        /** The bytes from one sector's ID field to the next's: data, CRC, gap 3 and the next mark. */
        private fun sectorLength(size: Int) = dataOffset(true) + size + 2 + GAP3 + idMark(true)

        /** The tracks an image of [size] bytes and [sides] sides fills: ADFS S, M or L. */
        private fun tracksFor(size: Int, sides: Int) = if (sides == 1 && size <= SMALL_TRACKS * TRACK_BYTES) SMALL_TRACKS else TRACKS

        /**
         * Reads an `.adf` ([sides] 1) or `.adl` ([sides] 2) image.
         * @throws IllegalArgumentException if it is empty or too big.
         */
        /** The disc [saveState] wrote. */
        fun restoreState(input: StateReader): Disc {
            val sides = input.int(1..2)
            val trackCount = input.int(1..TRACKS)
            val writeProtected = input.boolean()
            val tracks = Array(sides) {
                Array(TRACKS) {
                    val doubleDensity = input.boolean()
                    val sectors = List(input.int(0..MFM_TRACK_BYTES)) {
                        Sector(input.int(0..0xFF), input.int(0..0xFF), input.int(0..0xFF), input.int(0..3), input.int(), input.bytes())
                    }
                    Track(sectors, doubleDensity)
                }
            }
            return Disc(sides, trackCount, tracks).also { it.writeProtected = writeProtected }
        }

        fun parse(image: ByteArray, sides: Int): Disc {
            require(sides in 1..2)
            require(image.size <= TRACKS * sides * TRACK_BYTES) {
                "Disc image is larger than an 80-track ${if (sides == 2) "double" else "single"}-sided disc"
            }
            require(image.size >= 2 * SECTOR_SIZE) { "Disc image is too short to hold an ADFS free space map" }
            fun byte(i: Int) = if (i < image.size) image[i] else 0
            val trackCount = tracksFor(image.size, sides)
            val tracks = Array(sides) { side ->
                Array(TRACKS) { t ->
                    if (t >= trackCount) return@Array Track(emptyList(), doubleDensity = true)
                    Track(
                        (0 until SECTORS).map { s ->
                            val start = ((t * sides + side) * SECTORS + s) * SECTOR_SIZE
                            val data = ByteArray(SECTOR_SIZE) { byte(start + it) }
                            Sector(t, side, s, 1, GAP1 + idMark(true) + s * sectorLength(SECTOR_SIZE), data)
                        },
                        doubleDensity = true,
                    )
                }
            }
            return Disc(sides, trackCount, tracks)
        }

        /**
         * A freshly formatted ADFS disc: M (80 tracks, one side) or L (80 tracks,
         * both sides). It holds the free space map and an empty root directory,
         * `$`, as ADFS's format leaves it.
         */
        fun blank(sides: Int): Disc {
            require(sides in 1..2)
            val image = ByteArray(TRACKS * sides * TRACK_BYTES)
            val total = TRACKS * sides * SECTORS
            // Sector 0: free space starts; sector 1: their lengths. One free
            // area, from after the map and the root directory to the end.
            val root = 2
            val free = root + DIRECTORY_SECTORS
            putTriple(image, 0, free)
            putTriple(image, SECTOR_SIZE, total - free)
            putTriple(image, 0xFC, total)
            image[SECTOR_SIZE + 0xFE] = 3 // One entry in each list.
            image[0xFF] = mapChecksum(image, 0).toByte()
            image[SECTOR_SIZE + 0xFF] = mapChecksum(image, SECTOR_SIZE).toByte()
            // The root directory: "Hugo" at both ends, no entries, called $ and its own parent.
            val dir = root * SECTOR_SIZE
            "Hugo".forEachIndexed { i, c -> image[dir + 1 + i] = c.code.toByte(); image[dir + 0x4FB + i] = c.code.toByte() }
            image[dir + 0x4CC] = '$'.code.toByte()
            putTriple(image, dir + 0x4D6, root)
            image[dir + 0x4D9] = '$'.code.toByte()
            image[dir + 0x4DA] = 0x0D
            return parse(image, sides)
        }

        /** An ADFS directory is five sectors. */
        private const val DIRECTORY_SECTORS = 5

        private fun putTriple(image: ByteArray, at: Int, value: Int) {
            for (i in 0 until 3) image[at + i] = (value shr (8 * i)).toByte()
        }

        /**
         * The check byte at the end of each free space map sector: its other
         * bytes added from the last to the first with the carry, starting at 255.
         */
        internal fun mapChecksum(image: ByteArray, sector: Int): Int {
            var sum = 255
            var carry = 0
            for (i in 254 downTo 0) {
                sum += (image[sector + i].toInt() and 0xFF) + carry
                carry = if (sum > 0xFF) 1 else 0
                sum = sum and 0xFF
            }
            return sum
        }
    }
}
