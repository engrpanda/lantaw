package app.lantaw.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/**
 * Packs an H.264 stream into fragmented MP4, the form a browser's Media Source
 * Extensions can play. One video track, one frame per fragment for low delay.
 *
 * [sps] and [pps] may include their Annex B start codes.
 */
class Fmp4(private val width: Int, private val height: Int, sps: ByteArray, pps: ByteArray) {
    private val sps = nalUnits(sps).first()
    private val pps = nalUnits(pps).first()
    private var sequence = 0
    private var decodeTime = 0L

    /** The codec name the browser needs, for example "avc1.42c01f". */
    val codec: String = "avc1." + this.sps.copyOfRange(1, 4).joinToString("") { "%02x".format(it) }

    /** Must be sent once, before any fragment. */
    fun header(): ByteArray = join(
        box("ftyp", ascii("isom"), int(0x200), ascii("isomiso6avc1mp41")),
        box("moov", movieHeader(), track(), box("mvex", full("trex", 0, 0, int(1), int(1), int(0), int(0), int(0)))),
    )

    /** One encoded frame in Annex B form, lasting [duration] ticks of [TIMESCALE]. */
    fun fragment(frame: ByteArray, duration: Int, keyframe: Boolean): ByteArray {
        // MP4 prefixes each NAL unit with its length instead of a start code.
        val sample = join(*nalUnits(frame).flatMap { listOf(int(it.size), it) }.toTypedArray())
        sequence++
        val flags = if (keyframe) 0x02000000 else 0x01010000

        fun moof(dataOffset: Int) = box(
            "moof",
            full("mfhd", 0, 0, int(sequence)),
            box(
                "traf",
                full("tfhd", 0, 0x020000, int(1)),
                full("tfdt", 1, 0, long(decodeTime)),
                full("trun", 0, 0x000701, int(1), int(dataOffset), int(duration), int(sample.size), int(flags)),
            ),
        )

        // The data offset depends on the size of the box that contains it.
        val result = join(moof(moof(0).size + 8), box("mdat", sample))
        decodeTime += duration
        return result
    }

    private fun movieHeader() = full(
        "mvhd", 0, 0,
        int(0), int(0), int(TIMESCALE), int(0),
        int(0x00010000), short(0x0100), ByteArray(10), matrix(), ByteArray(24), int(2),
    )

    private fun track() = box(
        "trak",
        full(
            "tkhd", 0, 7,
            int(0), int(0), int(1), int(0), int(0), ByteArray(8),
            short(0), short(0), short(0), short(0), matrix(), int(width shl 16), int(height shl 16),
        ),
        box(
            "mdia",
            full("mdhd", 0, 0, int(0), int(0), int(TIMESCALE), int(0), short(0x55c4), short(0)),
            full("hdlr", 0, 0, int(0), ascii("vide"), ByteArray(12), ascii("Lantaw\u0000")),
            box(
                "minf",
                full("vmhd", 0, 1, ByteArray(8)),
                box("dinf", full("dref", 0, 0, int(1), full("url ", 0, 1))),
                box(
                    "stbl",
                    full("stsd", 0, 0, int(1), sampleEntry()),
                    full("stts", 0, 0, int(0)),
                    full("stsc", 0, 0, int(0)),
                    full("stsz", 0, 0, int(0), int(0)),
                    full("stco", 0, 0, int(0)),
                ),
            ),
        ),
    )

    private fun sampleEntry() = box(
        "avc1",
        ByteArray(6), short(1), ByteArray(16), short(width), short(height),
        int(0x00480000), int(0x00480000), int(0), short(1), ByteArray(32), short(0x18), short(-1),
        box(
            "avcC",
            byteArrayOf(1, sps[1], sps[2], sps[3], 0xff.toByte(), 0xe1.toByte()),
            short(sps.size), sps, byteArrayOf(1), short(pps.size), pps,
        ),
    )

    private fun matrix() = join(
        int(0x00010000), int(0), int(0), int(0), int(0x00010000), int(0), int(0), int(0), int(0x40000000),
    )

    companion object {
        const val TIMESCALE = 90_000

        /** Splits an Annex B stream at its 00 00 01 or 00 00 00 01 start codes. */
        fun nalUnits(data: ByteArray): List<ByteArray> {
            val starts = mutableListOf<Pair<Int, Int>>() // start code position, payload position
            var i = 0
            while (i + 2 < data.size) {
                if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                    val codeStart = if (i > 0 && data[i - 1] == 0.toByte()) i - 1 else i
                    starts.add(codeStart to i + 3)
                    i += 3
                } else {
                    i++
                }
            }
            if (starts.isEmpty()) return listOf(data)
            return starts.mapIndexed { index, (_, payload) ->
                data.copyOfRange(payload, starts.getOrNull(index + 1)?.first ?: data.size)
            }
        }

        private fun bytes(write: DataOutputStream.() -> Unit): ByteArray {
            val buffer = ByteArrayOutputStream()
            DataOutputStream(buffer).write()
            return buffer.toByteArray()
        }

        private fun int(value: Int) = bytes { writeInt(value) }
        private fun long(value: Long) = bytes { writeLong(value) }
        private fun short(value: Int) = bytes { writeShort(value) }
        private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)
        private fun join(vararg parts: ByteArray) = bytes { parts.forEach { write(it) } }

        private fun box(type: String, vararg parts: ByteArray): ByteArray {
            val body = join(*parts)
            return join(int(body.size + 8), ascii(type), body)
        }

        /** A box that starts with a version and flags. */
        private fun full(type: String, version: Int, flags: Int, vararg parts: ByteArray) =
            box(type, int((version shl 24) or flags), *parts)
    }
}
