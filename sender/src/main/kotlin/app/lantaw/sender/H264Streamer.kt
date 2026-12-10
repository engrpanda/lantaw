package app.lantaw.sender

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import app.lantaw.core.Fmp4
import app.lantaw.core.WebHost
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Compatible" mode: draws the screen into a hardware H.264 encoder and sends
 * the result to the browser as fragmented MP4. Starts on creation.
 */
class H264Streamer(private val stream: ScreenStream, private val host: WebHost) {
    private val width: Int
    private val height: Int
    private val codec = MediaCodec.createEncoderByType(MIME)
    private val surface: Surface
    private val renderer = EglRenderer("LantawVideo")
    @Volatile private var running = true

    init {
        val (screenWidth, screenHeight) = stream.size
        val scale = minOf(1f, MAX_SIDE.toFloat() / max(screenWidth, screenHeight))
        width = (screenWidth * scale).roundToInt() / 16 * 16
        height = (screenHeight * scale).roundToInt() / 16 * 16
        configure()
        surface = codec.createInputSurface()
        codec.start()
        renderer.init(stream.eglContext, EglBase.CONFIG_RECORDABLE, GlRectDrawer())
        renderer.createEglSurface(surface)
        renderer.setLayoutAspectRatio(width.toFloat() / height)
        stream.addSink(renderer)
    }

    private val drain = thread(name = "LantawEncoder") { drain() }

    fun stop() {
        running = false
        stream.removeSink(renderer)
        drain.join()
        renderer.release()
        codec.stop()
        codec.release()
        surface.release()
    }

    private fun configure() {
        val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        var mp4: Fmp4? = null
        var lastTimeUs = 0L
        var skipping = false
        var lastOutputAt = SystemClock.elapsedRealtime()
        try {
            while (running) {
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = codec.outputFormat
                    mp4 = Fmp4(width, height, format.bytes("csd-0"), format.bytes("csd-1")).also {
                        host.startVideo(it.codec)
                        host.sendVideo(it.header())
                    }
                    continue
                }
                if (index < 0) {
                    // A still screen produces no frames, which would freeze the browser on an
                    // old picture. Ask for the current one again.
                    if (SystemClock.elapsedRealtime() - lastOutputAt > IDLE_MS) {
                        lastOutputAt = SystemClock.elapsedRealtime()
                        stream.refresh()
                    }
                    continue
                }
                lastOutputAt = SystemClock.elapsedRealtime()

                val buffer = codec.getOutputBuffer(index)
                val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (buffer != null && info.size > 0 && !isConfig && mp4 != null) {
                    val frame = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(frame)
                    val keyframe = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    val elapsedUs = if (lastTimeUs == 0L) 33_000L else info.presentationTimeUs - lastTimeUs
                    lastTimeUs = info.presentationTimeUs

                    // On weak Wi-Fi, drop frames until the network catches up. Video can
                    // only resume at a keyframe.
                    if (host.videoIsBacklogged()) skipping = true else if (keyframe) skipping = false
                    if (!skipping) {
                        val ticks = (elapsedUs.coerceIn(1_000L, 200_000L) * Fmp4.TIMESCALE / 1_000_000L).toInt()
                        host.sendVideo(mp4.fragment(frame, ticks, keyframe))
                    }
                }
                codec.releaseOutputBuffer(index, false)
            }
        } catch (e: IllegalStateException) {
            Log.e(TAG, "Video encoder stopped", e)
        }
    }

    private fun MediaFormat.bytes(key: String): ByteArray {
        val buffer = checkNotNull(getByteBuffer(key)).duplicate()
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    private companion object {
        const val TAG = "Lantaw"
        const val MIME = "video/avc"
        const val MAX_SIDE = 1280
        const val BITRATE = 4_000_000
        const val IDLE_MS = 100L
    }
}
