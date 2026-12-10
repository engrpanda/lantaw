package app.lantaw.core

import java.io.ByteArrayOutputStream

/**
 * Packs an H.264 stream into an MPEG transport stream, the form a TV's built-in
 * video player understands best. Video only, one program.
 *
 * [sps] and [pps] must include their Annex B start codes, as Android's encoder
 * provides them. Not thread safe.
 */
class MpegTs(private val sps: ByteArray, private val pps: ByteArray) {
    private val counters = HashMap<Int, Int>()

    /**
     * One encoded frame in Annex B form, shown at [timeUs] counted from the start of
     * the stream. A keyframe's output can be decoded without anything before it.
     */
    fun frame(data: ByteArray, timeUs: Long, keyframe: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        if (keyframe) {
            section(out, PAT_PID, pat())
            section(out, PMT_PID, pmt())
        }

        val access = ByteArrayOutputStream()
        access.write(ACCESS_UNIT_DELIMITER)
        // A TV may join at any keyframe, so each one carries the decoder settings.
        if (keyframe) {
            access.write(sps)
            access.write(pps)
        }
        access.write(data)

        val clock = timeUs * 9 / 100 // microseconds to 90 kHz
        val pes = ByteArrayOutputStream()
        // Video PES header: unbounded length, presentation time only.
        pes.write(byteArrayOf(0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5))
        pes.write(timestamp(clock + PRESENTATION_DELAY))
        access.writeTo(pes)
        packets(out, VIDEO_PID, pes.toByteArray(), pcr = clock, randomAccess = keyframe)
        return out.toByteArray()
    }

    private fun packets(out: ByteArrayOutputStream, pid: Int, payload: ByteArray, pcr: Long, randomAccess: Boolean) {
        var offset = 0
        var first = true
        while (offset < payload.size) {
            // Adaptation field, without its length byte.
            var field = if (first) {
                val flags = 0x10 or if (randomAccess) 0x40 else 0
                byteArrayOf(
                    flags.toByte(),
                    (pcr shr 25).toByte(), (pcr shr 17).toByte(), (pcr shr 9).toByte(), (pcr shr 1).toByte(),
                    (((pcr and 1L) shl 7) or 0x7E).toByte(), 0,
                )
            } else {
                null
            }
            val room = PAYLOAD - (field?.let { it.size + 1 } ?: 0)
            val remaining = payload.size - offset
            if (remaining < room) {
                // The last packet is padded inside the adaptation field.
                val stuffing = room - remaining
                field = when {
                    field != null -> field + ByteArray(stuffing) { 0xFF.toByte() }
                    stuffing == 1 -> ByteArray(0)
                    else -> byteArrayOf(0) + ByteArray(stuffing - 2) { 0xFF.toByte() }
                }
            }
            header(out, pid, start = first, hasField = field != null)
            if (field != null) {
                out.write(field.size)
                out.write(field)
            }
            val count = minOf(remaining, PAYLOAD - (field?.let { it.size + 1 } ?: 0))
            out.write(payload, offset, count)
            offset += count
            first = false
        }
    }

    private fun header(out: ByteArrayOutputStream, pid: Int, start: Boolean, hasField: Boolean) {
        val counter = counters.getOrDefault(pid, 0)
        counters[pid] = (counter + 1) and 0x0F
        out.write(0x47)
        out.write((if (start) 0x40 else 0) or (pid shr 8))
        out.write(pid and 0xFF)
        out.write((if (hasField) 0x30 else 0x10) or counter)
    }

    /** A table that fits in one packet. */
    private fun section(out: ByteArrayOutputStream, pid: Int, table: ByteArray) {
        header(out, pid, start = true, hasField = false)
        out.write(0) // pointer field
        out.write(table)
        repeat(PAYLOAD - 1 - table.size) { out.write(0xFF) }
    }

    /** Lists the one program and where its description is. */
    private fun pat() = withCrc(
        byteArrayOf(
            0x00, 0xB0.toByte(), 13, 0, 1, 0xC1.toByte(), 0, 0,
            0, 1, (0xE0 or (PMT_PID shr 8)).toByte(), PMT_PID.toByte(),
        ),
    )

    /** Says the program is one H.264 video stream, which also carries the clock. */
    private fun pmt() = withCrc(
        byteArrayOf(
            0x02, 0xB0.toByte(), 18, 0, 1, 0xC1.toByte(), 0, 0,
            (0xE0 or (VIDEO_PID shr 8)).toByte(), VIDEO_PID.toByte(), 0xF0.toByte(), 0,
            0x1B, (0xE0 or (VIDEO_PID shr 8)).toByte(), VIDEO_PID.toByte(), 0xF0.toByte(), 0,
        ),
    )

    private fun withCrc(table: ByteArray): ByteArray {
        val crc = crc32(table)
        return table + byteArrayOf((crc shr 24).toByte(), (crc shr 16).toByte(), (crc shr 8).toByte(), crc.toByte())
    }

    private fun timestamp(value: Long) = byteArrayOf(
        (0x21 or ((value shr 29).toInt() and 0x0E)).toByte(),
        (value shr 22).toByte(),
        (((value shr 14).toInt() and 0xFE) or 1).toByte(),
        (value shr 7).toByte(),
        (((value shl 1).toInt() and 0xFE) or 1).toByte(),
    )

    companion object {
        const val PACKET = 188
        const val PAT_PID = 0
        const val PMT_PID = 0x1000
        const val VIDEO_PID = 0x100
        private const val PAYLOAD = PACKET - 4

        /** How far ahead of the clock each picture is shown, in 90 kHz ticks (0.2 s). */
        private const val PRESENTATION_DELAY = 18_000L
        private val ACCESS_UNIT_DELIMITER = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())

        /** The checksum MPEG tables use. Zero when run over a table including its checksum. */
        fun crc32(data: ByteArray): Int {
            var crc = -1
            for (byte in data) {
                crc = crc xor (byte.toInt() shl 24)
                repeat(8) { crc = if (crc < 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
            }
            return crc
        }
    }
}
