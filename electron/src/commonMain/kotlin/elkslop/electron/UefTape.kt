// SPDX-FileCopyrightText: 2026 The Elkslop contributors
// SPDX-License-Identifier: BSD-3-Clause

package elkslop.electron

import elkslop.cpu.StateReader
import elkslop.cpu.StateWriter

/**
 * A cassette: tape bits in order, with a play/record position. It plays one bit
 * each time the ULA asks and records one each time the ULA writes, so it only
 * moves while the motor runs. Playing past the end gives silence and leaves the
 * position at the end; recording overwrites from the position and lengthens
 * the tape as needed. [blank] makes an empty tape to record on, and [toUef]
 * writes the tape out as a UEF image.
 *
 * Understands data (&0100, &0102, &0104), carrier (&0110, &0111) and gap (&0112,
 * &0116) chunks. Other chunks don't change the signal this model can represent,
 * such as security cycles (&0114), and are skipped. Takes plain UEF bytes: images
 * are usually gzipped, and the host unpacks them.
 */
class UefTape private constructor(private var bits: ByteArray, size: Int) : CassettePort {
    /** Bits recorded, from the start of the tape. */
    var length: Int = size
        private set

    /** Tape position in bit periods: 1/1200 of a second each. */
    var position: Int = 0
        private set
    val atEnd: Boolean get() = position >= length

    /** Seconds of tape, at 1200 bits a second. */
    val seconds: Double get() = length / BITS_PER_SECOND.toDouble()

    fun rewind() { position = 0 }

    /** Writes the tape as it is now, recordings and position included, for [restoreState]. */
    fun saveState(out: StateWriter) {
        out.bytes(bits, 0, length)
        out.int(position)
    }

    override fun readBit(): TapeBit {
        if (atEnd) return TapeBit.SILENCE
        return when (bits[position++]) {
            ZERO -> TapeBit.ZERO
            ONE -> TapeBit.ONE
            else -> TapeBit.SILENCE
        }
    }

    override fun writeBit(bit: TapeBit) {
        if (position >= bits.size) bits = bits.copyOf(maxOf(bits.size * 2, position + 1, 1 shl 16))
        bits[position++] = when (bit) {
            TapeBit.ZERO -> ZERO
            TapeBit.ONE -> ONE
            TapeBit.SILENCE -> SILENCE
        }
        if (position > length) length = position
    }

    /**
     * The tape as a UEF image. Runs of standard 8N1 bytes become &0100 chunks,
     * runs of carrier &0110, silence &0112, and anything else explicit bits
     * (&0102), so [parse] gives back the same bits.
     */
    fun toUef(): ByteArray {
        val out = UefWriter()
        var i = 0
        while (i < length) {
            when (bits[i]) {
                SILENCE, ONE -> {
                    val value = bits[i]
                    var end = i
                    while (end < length && bits[end] == value) end++
                    var count = end - i
                    while (count > 0) {
                        val chunk = minOf(count, MAX_RUN_BITS)
                        // Both count half periods of 1200 Hz: two 2400 Hz cycles, or one gap bit, per bit.
                        out.chunk(if (value == ONE) 0x0110 else 0x0112, u16(chunk * 2))
                        count -= chunk
                    }
                    i = end
                }
                else -> {
                    val bytes = ArrayList<Byte>()
                    var j = i
                    while (true) {
                        val byte = frameAt(j) ?: break
                        bytes += byte.toByte()
                        j += 10
                    }
                    if (bytes.isNotEmpty()) {
                        out.chunk(0x0100, bytes.toByteArray())
                        i = j
                    } else {
                        // Not a byte: copy bits up to the next carrier or silence.
                        var end = i + 1
                        while (end < length && bits[end] == ZERO) end++
                        val count = end - i
                        val packed = ByteArray(1 + (count + 7) / 8)
                        packed[0] = ((8 - count % 8) % 8).toByte()
                        for (k in 0 until count) {
                            if (bits[i + k] == ONE) packed[1 + k / 8] = (packed[1 + k / 8].toInt() or (1 shl (k % 8))).toByte()
                        }
                        out.chunk(0x0102, packed)
                        i = end
                    }
                }
            }
        }
        return out.bytes()
    }

    /** The 8N1 byte framed at [start], or null. */
    private fun frameAt(start: Int): Int? {
        if (start + 10 > length || bits[start] != ZERO || bits[start + 9] != ONE) return null
        var value = 0
        for (bit in 0 until 8) {
            when (bits[start + 1 + bit]) {
                ONE -> value = value or (1 shl bit)
                ZERO -> {}
                else -> return null
            }
        }
        return value
    }

    private class UefWriter {
        private val data = ArrayList<Byte>()

        init {
            MAGIC.forEach { data += it.code.toByte() }
            data += 10 // UEF version 0.10
            data += 0
        }

        fun chunk(id: Int, body: ByteArray) {
            for (b in u16(id)) data += b
            for (shift in listOf(0, 8, 16, 24)) data += (body.size ushr shift).toByte()
            for (b in body) data += b
        }

        fun bytes() = data.toByteArray()
    }

    private class Recorder {
        var bits = ByteArray(1 shl 16)
        var size = 0

        fun add(bit: Byte, count: Int = 1) {
            if (size + count > bits.size) bits = bits.copyOf(maxOf(bits.size * 2, size + count))
            bits.fill(bit, size, size + count)
            size += count
        }

        fun addByte(value: Int, dataBits: Int = 8, parity: Char = 'N', stopBits: Int = 1) {
            add(ZERO)
            var ones = 0
            for (i in 0 until dataBits) {
                val bit = (value ushr i) and 1
                ones += bit
                add(if (bit == 1) ONE else ZERO)
            }
            if (parity == 'E' || parity == 'O') {
                val wantOdd = parity == 'O'
                add(if ((ones % 2 == 1) == wantOdd) ZERO else ONE)
            }
            add(ONE, stopBits)
        }

        /** A carrier of [cycles] 2400 Hz cycles: a 1 bit is two cycles. */
        fun addCarrier(cycles: Int) = add(ONE, (cycles + 1) / 2)
    }

    companion object {
        private const val ZERO: Byte = 0
        private const val ONE: Byte = 1
        private const val SILENCE: Byte = 2
        private const val BITS_PER_SECOND = 1200
        private const val MAX_GAP_SECONDS = 3600f
        private const val MAX_RUN_BITS = 0x7FFF
        private const val HEADER_SIZE = 12
        private const val CHUNK_HEADER_SIZE = 6
        private const val MAGIC = "UEF File!\u0000"

        /** An empty tape, for recording. */
        fun blank(): UefTape = UefTape(ByteArray(1 shl 16), 0)

        /** @throws IllegalArgumentException if [image] is not a well-formed UEF file. */
        /** The tape [saveState] wrote. */
        fun restoreState(input: StateReader): UefTape {
            val bits = input.bytes()
            require(bits.all { it in 0..2 }) { "The save state is damaged" }
            return UefTape(bits.copyOf(maxOf(bits.size, 1 shl 16)), bits.size).also {
                it.position = input.int(0..Int.MAX_VALUE)
            }
        }

        fun parse(image: ByteArray): UefTape {
            require(image.size >= HEADER_SIZE && MAGIC.indices.all { image[it].toInt() == MAGIC[it].code }) {
                "Not a UEF tape image"
            }
            val recorder = Recorder()
            var offset = HEADER_SIZE
            while (offset < image.size) {
                require(image.size - offset >= CHUNK_HEADER_SIZE) { "UEF image is truncated" }
                val id = image.u16(offset)
                val size = image.u16(offset + 2).toLong() or (image.u16(offset + 4).toLong() shl 16)
                val start = offset + CHUNK_HEADER_SIZE
                require(size <= image.size - start) { "UEF chunk ${chunkName(id)} is truncated" }
                recorder.addChunk(id, image, start, size.toInt())
                offset = start + size.toInt()
            }
            return UefTape(recorder.bits, recorder.size)
        }

        private fun Recorder.addChunk(id: Int, image: ByteArray, start: Int, size: Int) {
            val end = start + size
            fun need(bytes: Int) = require(size >= bytes) { "UEF chunk ${chunkName(id)} is too short" }
            when (id) {
                0x0100 -> for (i in start until end) addByte(image.u8(i))
                0x0102 -> {
                    need(1)
                    val count = (size - 1) * 8 - image.u8(start)
                    require(count >= 0) { "UEF chunk &0102 has a bad bit count" }
                    for (i in 0 until count) {
                        add(if ((image.u8(start + 1 + i / 8) ushr (i % 8)) and 1 == 1) ONE else ZERO)
                    }
                }
                0x0104 -> {
                    need(3)
                    val dataBits = image.u8(start)
                    val parity = image.u8(start + 1).toChar()
                    // A negative stop count asks for an extra short wave: not modelled.
                    val stopBits = kotlin.math.abs(image[start + 2].toInt())
                    require(dataBits in 1..8 && parity in "NEO" && stopBits in 0..2) {
                        "UEF chunk &0104 has an unknown format"
                    }
                    for (i in start + 3 until end) addByte(image.u8(i), dataBits, parity, stopBits)
                }
                0x0110 -> {
                    need(2)
                    addCarrier(image.u16(start))
                }
                0x0111 -> {
                    need(4)
                    addCarrier(image.u16(start))
                    addByte(0xAA)
                    addCarrier(image.u16(start + 2))
                }
                // Gap length counts half periods of the 1200 Hz base frequency.
                0x0112 -> {
                    need(2)
                    add(SILENCE, (image.u16(start) + 1) / 2)
                }
                0x0116 -> {
                    need(4)
                    val bits = image.u16(start).toLong() or (image.u16(start + 2).toLong() shl 16)
                    val seconds = Float.fromBits(bits.toInt())
                    require(seconds in 0f..MAX_GAP_SECONDS) { "UEF chunk &0116 has a bad gap length" }
                    add(SILENCE, (seconds * BITS_PER_SECOND).toInt())
                }
            }
        }

        private fun ByteArray.u8(offset: Int) = this[offset].toInt() and 0xFF
        private fun ByteArray.u16(offset: Int) = u8(offset) or (u8(offset + 1) shl 8)
        private fun u16(value: Int) = byteArrayOf(value.toByte(), (value ushr 8).toByte())

        private fun chunkName(id: Int) = "&" + id.toString(16).uppercase().padStart(4, '0')
    }
}
