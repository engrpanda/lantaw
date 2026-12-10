package app.lantaw.sender

import app.lantaw.core.Fmp4
import app.lantaw.core.WebHost
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Compatible" mode: sends the screen to the browser as H.264 in fragmented MP4.
 * Starts on creation.
 */
class H264Streamer(stream: ScreenStream, private val host: WebHost) : H264Encoder.Output {
    private val width: Int
    private val height: Int

    private var mp4: Fmp4? = null
    private var lastTimeUs = 0L
    private var skipping = false

    init {
        val (screenWidth, screenHeight) = stream.videoSize
        val scale = minOf(1f, MAX_SIDE.toFloat() / max(screenWidth, screenHeight))
        width = (screenWidth * scale).roundToInt() / 16 * 16
        height = (screenHeight * scale).roundToInt() / 16 * 16
    }

    private val encoder = H264Encoder(stream, width, height, letterbox = true, output = this)

    fun stop() = encoder.stop()

    override fun onFormat(sps: ByteArray, pps: ByteArray) {
        mp4 = Fmp4(width, height, sps, pps).also {
            host.startVideo(it.codec)
            host.sendVideo(it.header())
        }
    }

    override fun onFrame(frame: ByteArray, timeUs: Long, keyframe: Boolean) {
        val mp4 = mp4 ?: return
        val elapsedUs = if (lastTimeUs == 0L) 33_000L else timeUs - lastTimeUs
        lastTimeUs = timeUs

        // On weak Wi-Fi, drop frames until the network catches up. Video can
        // only resume at a keyframe.
        if (host.videoIsBacklogged()) skipping = true else if (keyframe) skipping = false
        if (!skipping) {
            val ticks = (elapsedUs.coerceIn(1_000L, 200_000L) * Fmp4.TIMESCALE / 1_000_000L).toInt()
            host.sendVideo(mp4.fragment(frame, ticks, keyframe))
        }
    }

    private companion object {
        const val MAX_SIDE = 1280
    }
}
