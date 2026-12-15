// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/** A floppy drive: the disc in it and where its head is. */
class DiscDrive {
    var disc: Disc? = null
    var headTrack: Int = 0
        internal set
}

/**
 * The WD1770 floppy disc controller of the Plus 3, with two drives, and the
 * drive control latch beside it.
 *
 * The latch, written at `&FCC0`: bits 0 and 1 select drive 0 or 1, 2 the side,
 * 3 single density, 5 low holds the 1770 in reset. The 1770's status/command,
 * track, sector and data registers are [read] and [write] 0-3, at `&FCC4-&FCC7`.
 * Its INTRQ and DRQ aren't wired to the CPU on the Plus 3: ADFS polls the
 * status register for each byte.
 *
 * Discs are modelled sector by sector ([Disc]). The disc turns at 300 rpm; a
 * byte passes every 32 µs at double density and every 64 µs at single, and a
 * command finds only sectors written at the density the latch selects. Sectors
 * are found where they lie on the track. Steps take 6, 12, 20 or 30 ms as the
 * command's rate bits say; commands that start the motor wait six turns for it
 * unless told not to, and it stops after ten idle turns. A missing sector is
 * reported after five turns. A drive without a disc gives no index pulses, so a
 * command on it waits until it is abandoned, as on a real drive. A byte the CPU
 * doesn't take or give in time is lost: reading carries on, writing stops.
 *
 * Write Track takes the track from the CPU as a format program builds it. At
 * single density `&FE` after the `&00` sync bytes starts an ID field and
 * `&F8`-`&FB` a data field; at double density they follow the `&F5` bytes that
 * write the `&A1` sync marks. `&F7` writes the two CRC bytes. The sectors it
 * finds replace the track's.
 *
 * Commands and status bits are from the WD177x datasheet; MAME's `wd_fdc.cpp`
 * and its Plus 3 driver (`src/devices/bus/electron/plus3.cpp`) were consulted
 * for the order of events and the wiring. Adapted from Beebslop's WD1770,
 * itself adapted from Arcslop's WD1772.
 */
class Wd1770 {
    val drives = arrayOf(DiscDrive(), DiscDrive())

    /** The drive control latch, as last written. */
    var control = 0
        private set
    private var selected = -1
    private var side = 0
    private var doubleDensity = false

    private var trackRegister = 0
    private var sectorRegister = 0
    private var dataRegister = 0
    private var command = 0
    private var direction = 1

    private var busy = false
    private var typeOne = true
    private var flags = 0
    private var dataRequest = false
    private var intrq = false

    var motorOn = false
        private set
    private var spunUp = false
    private var idleTurns = 0
    private var indexesToWait = -1
    private var afterIndexes: (() -> Unit)? = null

    /** Ticks since the index hole; both drives turn in step. */
    private var revolution = 0
    private var wait = 0
    private var action: (() -> Unit)? = null

    // A transfer under way.
    private var sector: Disc.Sector? = null
    private var bytes = ByteArray(0)
    private var position = 0
    private val formatted = ArrayList<Byte>()

    private val disc: Disc? get() = if (selected >= 0) drives[selected].disc else null

    /** A command is under way; [save] can't keep one, so it is best to wait for it to end. */
    val commandRunning: Boolean get() = busy

    /**
     * The registers, the motor and the heads; the discs are media, saved apart
     * ([Disc.saveState]). A command under way can't be kept: it is saved as
     * though abandoned, ending with Record Not Found, so ADFS retries it.
     */
    internal fun save(out: StateWriter) {
        out.int(control)
        out.int(trackRegister)
        out.int(sectorRegister)
        out.int(dataRegister)
        out.int(command)
        out.int(direction)
        out.int(if (busy) flags or RECORD_NOT_FOUND else flags)
        out.boolean(typeOne)
        out.boolean(dataRequest && !busy)
        out.boolean(intrq || busy)
        out.boolean(motorOn)
        out.boolean(spunUp)
        out.int(idleTurns)
        out.int(revolution)
        for (drive in drives) out.int(drive.headTrack)
    }

    internal fun restore(input: StateReader) {
        resetChip()
        control = input.int(0..0xFF)
        selected = when {
            control and 1 != 0 -> 0
            control and 2 != 0 -> 1
            else -> -1
        }
        side = (control shr 2) and 1
        doubleDensity = control and 0x08 == 0
        trackRegister = input.int(0..0xFF)
        sectorRegister = input.int(0..0xFF)
        dataRegister = input.int(0..0xFF)
        command = input.int(0..0xFF)
        direction = input.int(-1..1)
        flags = input.int(0..0xFF)
        typeOne = input.boolean()
        dataRequest = input.boolean()
        intrq = input.boolean()
        motorOn = input.boolean()
        spunUp = input.boolean()
        idleTurns = input.int()
        revolution = input.int(0 until REVOLUTION)
        for (drive in drives) drive.headTrack = input.int(0..MAX_HEAD_TRACK)
    }

    /** INTRQ: the last command has finished. Not wired to the CPU on the Plus 3. */
    val interrupt: Boolean get() = intrq

    /** Ticks for one byte to pass the head at the density selected now. */
    private val byteTicks: Int get() = if (doubleDensity) MFM_BYTE_TICKS else FM_BYTE_TICKS

    fun read(register: Int): Int = when (register and 3) {
        0 -> {
            intrq = false
            status()
        }
        1 -> trackRegister
        2 -> sectorRegister
        else -> {
            dataRequest = false
            dataRegister
        }
    }

    /** Read for the debugger, without clearing INTRQ or DRQ. */
    fun peek(register: Int): Int = when (register and 3) {
        0 -> status()
        1 -> trackRegister
        2 -> sectorRegister
        else -> dataRegister
    }

    fun write(register: Int, value: Int) {
        val byte = value and 0xFF
        when (register and 3) {
            0 -> command(byte)
            1 -> if (!busy) trackRegister = byte
            2 -> if (!busy) sectorRegister = byte
            else -> {
                dataRegister = byte
                dataRequest = false
            }
        }
    }

    fun writeControl(value: Int) {
        control = value and 0xFF
        selected = when {
            value and 1 != 0 -> 0
            value and 2 != 0 -> 1
            else -> -1
        }
        side = (value shr 2) and 1
        doubleDensity = value and 0x08 == 0
        if (value and 0x20 == 0) resetChip()
    }

    /** The machine's reset clears the latch, which holds the 1770 in reset. */
    fun reset() {
        writeControl(0)
    }

    private fun resetChip() {
        busy = false
        typeOne = true
        flags = 0
        action = null
        wait = 0
        afterIndexes = null
        indexesToWait = -1
        trackRegister = 0
        sectorRegister = 1
        dataRequest = false
        intrq = false
        motorOn = false
        spunUp = false
    }

    private fun status(): Int {
        var value = flags
        if (motorOn) value = value or 0x80
        if (busy) value = value or 0x01
        if (typeOne) {
            if (disc?.writeProtected == true) value = value or 0x40
            if (spunUp) value = value or 0x20
            if (selected >= 0 && drives[selected].headTrack == 0) value = value or 0x04
            if (indexPulse()) value = value or 0x02
        } else if (dataRequest) {
            value = value or 0x02
        }
        return value
    }

    private fun indexPulse(): Boolean = disc != null && motorOn && revolution < INDEX_PULSE

    // ---------------------------------------------------------------- commands

    private fun command(value: Int) {
        if (value and 0xF0 == 0xD0) {
            forceInterrupt(value)
            return
        }
        if (busy) return
        command = value
        intrq = false
        dataRequest = false
        busy = true
        flags = 0
        typeOne = value < 0x80
        idleTurns = 0
        val spinUp = !motorOn && value and 0x08 == 0
        motorOn = true
        if (spinUp) {
            spunUp = false
            afterTurns(6) {
                spunUp = true
                begin()
            }
        } else {
            after(byteTicks) { begin() }
        }
    }

    private fun begin() {
        when (command ushr 4) {
            0x0 -> stepTo(0, restore = true)
            0x1 -> stepTo(dataRegister, restore = false)
            0x2, 0x3 -> step(direction)
            0x4, 0x5 -> step(1)
            0x6, 0x7 -> step(-1)
            0x8, 0x9 -> settleThen { findSector { readSector() } }
            0xA, 0xB -> if (disc?.writeProtected == true) {
                flags = flags or WRITE_PROTECT
                finish()
            } else {
                settleThen { findSector { writeSector() } }
            }
            0xC -> settleThen { readAddress() }
            0xE -> settleThen { finish() } // Read Track: not modelled
            else -> if (disc?.writeProtected == true) {
                flags = flags or WRITE_PROTECT
                finish()
            } else {
                settleThen { writeTrack() }
            }
        }
    }

    private fun stepTicks(): Int = STEP_MS[command and 3] * TICKS_PER_MS

    private fun stepTo(target: Int, restore: Boolean) {
        val drive = selected
        val from = if (restore) 255 else trackRegister
        val steps = if (restore) (if (drive >= 0) drives[drive].headTrack else 0) else kotlin.math.abs(target - from)
        if (target != from) direction = if (target > from) 1 else -1
        if (drive >= 0) {
            val head = drives[drive]
            head.headTrack = if (restore) 0 else (head.headTrack + (target - from)).coerceIn(0, MAX_HEAD_TRACK)
        }
        trackRegister = target
        after(steps * stepTicks() + 1) { verifyThen() }
    }

    private fun step(towards: Int) {
        direction = towards
        val drive = selected
        if (drive >= 0) drives[drive].headTrack = (drives[drive].headTrack + towards).coerceIn(0, MAX_HEAD_TRACK)
        if (command and 0x10 != 0) trackRegister = (trackRegister + towards) and 0xFF
        after(stepTicks()) { verifyThen() }
    }

    /** With the verify bit, check an ID field on this track carries the track register's number. */
    private fun verifyThen() {
        if (command and 0x04 == 0) {
            finish()
            return
        }
        after(SETTLE) {
            val match = currentTrack().firstOrNull { it.track == trackRegister }
            if (match == null) {
                afterTurns(5) {
                    flags = flags or RECORD_NOT_FOUND
                    finish()
                }
            } else {
                after(untilIdEnd(match)) { finish() }
            }
        }
    }

    private fun settleThen(next: () -> Unit) {
        if (command and 0x04 != 0) after(SETTLE) { next() } else next()
    }

    /** The sectors under the head, if they were written at the density selected now. */
    private fun currentTrack(): List<Disc.Sector> {
        val drive = selected
        if (drive < 0) return emptyList()
        val track = drives[drive].disc?.track(side, drives[drive].headTrack) ?: return emptyList()
        return if (track.doubleDensity == doubleDensity) track.sectors else emptyList()
    }

    /** Ticks until [target]'s ID field and its CRC have next passed the head. */
    private fun untilIdEnd(target: Disc.Sector): Int {
        val at = ((target.position + ID_BYTES) * byteTicks) % REVOLUTION
        return ((at - revolution) % REVOLUTION + REVOLUTION) % REVOLUTION + 1
    }

    /** From the end of the ID field to the first data byte. */
    private fun idToData(): Int = (Disc.dataOffset(doubleDensity) - ID_BYTES) * byteTicks

    private fun findSector(then: () -> Unit) {
        val found = currentTrack().firstOrNull { it.track == trackRegister && it.number == sectorRegister }
        if (found == null) {
            afterTurns(5) {
                flags = flags or RECORD_NOT_FOUND
                finish()
            }
            return
        }
        sector = found
        after(untilIdEnd(found)) { then() }
    }

    private fun readSector() {
        bytes = sector!!.data
        position = 0
        after(idToData()) { readByte() }
    }

    private fun readByte() {
        if (position < bytes.size) {
            if (dataRequest) flags = flags or LOST_DATA
            dataRegister = bytes[position++].toInt() and 0xFF
            dataRequest = true
            after(byteTicks) { readByte() }
            return
        }
        // The CRC, then on to the next sector for a multiple-sector read.
        after(2 * byteTicks) {
            if (command and 0x10 != 0) {
                sectorRegister = (sectorRegister + 1) and 0xFF
                findSector { readSector() }
            } else {
                finish()
            }
        }
    }

    private fun writeSector() {
        val target = sector!!
        position = 0
        dataRequest = true
        // The first byte must come within the gap before the data field.
        after(idToData()) {
            if (dataRequest) {
                flags = flags or LOST_DATA
                finish()
                return@after
            }
            writeByte(target)
        }
    }

    private fun writeByte(target: Disc.Sector) {
        if (position > 0 && dataRequest) {
            flags = flags or LOST_DATA
            dataRegister = 0
        }
        target.data[position++] = dataRegister.toByte()
        if (position < target.data.size) {
            dataRequest = true
            after(byteTicks) { writeByte(target) }
        } else {
            disc?.changed()
            after(2 * byteTicks) {
                if (command and 0x10 != 0) {
                    sectorRegister = (sectorRegister + 1) and 0xFF
                    findSector { writeSector() }
                } else {
                    finish()
                }
            }
        }
    }

    private fun readAddress() {
        val track = currentTrack()
        if (track.isEmpty()) {
            afterTurns(5) {
                flags = flags or RECORD_NOT_FOUND
                finish()
            }
            return
        }
        // The next ID field round.
        val next = track.minBy { untilIdEnd(it) }
        after(untilIdEnd(next)) {
            bytes = byteArrayOf(next.track.toByte(), next.head.toByte(), next.number.toByte(), next.sizeCode.toByte(), 0, 0)
            position = 0
            sectorRegister = next.track
            readIdByte()
        }
    }

    private fun readIdByte() {
        if (position < bytes.size) {
            if (dataRequest) flags = flags or LOST_DATA
            dataRegister = bytes[position++].toInt() and 0xFF
            dataRequest = true
            after(byteTicks) { readIdByte() }
        } else {
            finish()
        }
    }

    private fun writeTrack() {
        formatted.clear()
        dataRequest = true
        // Writing starts at the index hole and runs for one turn.
        afterTurns(1) {
            if (dataRequest) {
                flags = flags or LOST_DATA
                finish()
                return@afterTurns
            }
            position = 0
            formatByte()
        }
    }

    private fun formatByte() {
        if (position > 0 && dataRequest) flags = flags or LOST_DATA
        val value = if (dataRequest && position > 0) 0xFF else dataRegister
        if (value == 0xF7) {
            // Two CRC bytes.
            formatted.add(0)
            formatted.add(0)
            position += 2
        } else {
            formatted.add(value.toByte())
            position++
        }
        val trackBytes = if (doubleDensity) Disc.MFM_TRACK_BYTES else Disc.FM_TRACK_BYTES
        if (position < trackBytes) {
            dataRequest = true
            after(byteTicks) { formatByte() }
        } else {
            dataRequest = false
            val drive = selected
            val target = disc
            if (drive >= 0 && target != null && side < target.sides) {
                target.format(side, drives[drive].headTrack, parseTrack(formatted, doubleDensity), doubleDensity)
            }
            finish()
        }
    }

    /**
     * The sectors in a track as Write Track was given it. A mark counts after
     * a sync byte: `&00` at single density, `&F5` (written as `&A1`) at double.
     */
    private fun parseTrack(stream: List<Byte>, mfm: Boolean): List<Disc.Sector> {
        val sync = if (mfm) 0xF5 else 0x00
        val sectors = mutableListOf<Disc.Sector>()
        var i = 0
        var id: IntArray? = null
        var idPosition = 0
        while (i < stream.size) {
            val b = stream[i].toInt() and 0xFF
            val afterSync = i > 0 && (stream[i - 1].toInt() and 0xFF) == sync
            if (afterSync && b == 0xFE && i + 4 < stream.size) {
                id = IntArray(4) { stream[i + 1 + it].toInt() and 0xFF }
                idPosition = i + 1
                i += 5
                continue
            }
            if (afterSync && b in 0xF8..0xFB && id != null) {
                val size = 128 shl (id[3] and 3)
                val data = ByteArray(size) { stream.getOrElse(i + 1 + it) { 0 } }
                sectors += Disc.Sector(id[0], id[1], id[2], id[3] and 3, idPosition, data)
                id = null
                i += size + 1
                continue
            }
            i++
        }
        return sectors
    }

    private fun forceInterrupt(value: Int) {
        if (busy) {
            busy = false
            action = null
            wait = 0
            afterIndexes = null
            indexesToWait = -1
            dataRequest = false
        } else {
            typeOne = true
            flags = 0
        }
        if (value and 0x08 != 0) intrq = true
        idleTurns = 0
    }

    private fun finish() {
        busy = false
        dataRequest = false
        intrq = true
        idleTurns = 0
    }

    // ---------------------------------------------------------------- time

    private fun after(ticks: Int, next: () -> Unit) {
        action = next
        wait = maxOf(1, ticks)
    }

    /** Run [next] once [turns] index pulses have passed; with no disc there are none. */
    private fun afterTurns(turns: Int, next: () -> Unit) {
        action = null
        wait = 0
        afterIndexes = next
        indexesToWait = turns
    }

    /** One 2 MHz tick. */
    fun tick() {
        if (++revolution >= REVOLUTION) {
            revolution = 0
            index()
        }
        if (wait > 0 && --wait == 0) {
            val next = action
            action = null
            next?.invoke()
        }
    }

    private fun index() {
        if (!motorOn) return
        if (disc != null && indexesToWait > 0 && --indexesToWait == 0) {
            val next = afterIndexes
            afterIndexes = null
            indexesToWait = -1
            next?.invoke()
        }
        if (!busy && ++idleTurns >= MOTOR_OFF_TURNS) {
            motorOn = false
            spunUp = false
        }
    }

    companion object {
        private const val TICKS_PER_MS = ElectronClock.TICKS_PER_SECOND / 1000

        /** A byte at single density: 64 µs. */
        const val FM_BYTE_TICKS = 128

        /** A byte at double density: 32 µs. */
        const val MFM_BYTE_TICKS = 64

        /** One turn at 300 rpm, the same at either density. */
        const val REVOLUTION = Disc.FM_TRACK_BYTES * FM_BYTE_TICKS
        private const val INDEX_PULSE = 4 * TICKS_PER_MS

        /** A sector's position is its first ID byte: four ID bytes and the CRC follow. */
        private const val ID_BYTES = 6
        private val STEP_MS = intArrayOf(6, 12, 20, 30)
        private const val SETTLE = 30 * TICKS_PER_MS
        private const val MOTOR_OFF_TURNS = 10
        private const val MAX_HEAD_TRACK = 83

        private const val WRITE_PROTECT = 0x40
        private const val RECORD_NOT_FOUND = 0x10
        private const val LOST_DATA = 0x04
    }
}
