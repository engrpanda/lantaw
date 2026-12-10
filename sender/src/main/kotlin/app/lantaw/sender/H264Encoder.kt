package app.lantaw.sender

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.RendererCommon
import kotlin.concurrent.thread

/**
 * Draws the screen into a hardware H.264 encoder. Starts on creation.
 *
 * With [letterbox] the picture keeps its shape inside a [width] x [height] video,
 * with black bars; otherwise it is cropped to fill it.
 */
class H264Encoder(
    private val stream: ScreenStream,
    val width: Int,
    val height: Int,
    letterbox: Boolean,
    private val output: Output,
) {
    /** Called on the encoder's own thread. */
    interface Output {
        /** The decoder settings, including start codes. Comes before the first frame. */
        fun onFormat(sps: ByteArray, pps: ByteArray)

        /** One Annex B frame. */
        fun onFrame(frame: ByteArray, timeUs: Long, keyframe: Boolean)
    }

    private val codec = MediaCodec.createEncoderByType(MIME)
    private val surface: Surface
    private val renderer = EglRenderer("LantawVideo")
    @Volatile private var running = true

    init {
        configure()
        surface = codec.createInputSurface()
        codec.start()
        val drawer = GlRectDrawer()
        renderer.init(stream.eglContext, EglBase.CONFIG_RECORDABLE, if (letterbox) Letterbox(drawer) else drawer)
        renderer.createEglSurface(surface)
        if (!letterbox) renderer.setLayoutAspectRatio(width.toFloat() / height)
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
        var lastOutputAt = SystemClock.elapsedRealtime()
        try {
            while (running) {
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val format = codec.outputFormat
                    output.onFormat(format.bytes("csd-0"), format.bytes("csd-1"))
                    continue
                }
                if (index < 0) {
                    // A still screen produces no frames, which would freeze the viewer on an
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
                if (buffer != null && info.size > 0 && !isConfig) {
                    val frame = ByteArray(info.size)
                    buffer.position(info.offset)
                    buffer.get(frame)
                    val keyframe = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    output.onFrame(frame, info.presentationTimeUs, keyframe)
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

    /** Shrinks each frame to fit the video without cropping. */
    private class Letterbox(private val drawer: RendererCommon.GlDrawer) : RendererCommon.GlDrawer by drawer {
        override fun drawOes(
            oesTextureId: Int, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
            viewportX: Int, viewportY: Int, viewportWidth: Int, viewportHeight: Int,
        ) = fit(frameWidth, frameHeight, viewportWidth, viewportHeight) { x, y, w, h ->
            drawer.drawOes(oesTextureId, texMatrix, frameWidth, frameHeight, viewportX + x, viewportY + y, w, h)
        }

        override fun drawRgb(
            textureId: Int, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
            viewportX: Int, viewportY: Int, viewportWidth: Int, viewportHeight: Int,
        ) = fit(frameWidth, frameHeight, viewportWidth, viewportHeight) { x, y, w, h ->
            drawer.drawRgb(textureId, texMatrix, frameWidth, frameHeight, viewportX + x, viewportY + y, w, h)
        }

        override fun drawYuv(
            yuvTextures: IntArray, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int,
            viewportX: Int, viewportY: Int, viewportWidth: Int, viewportHeight: Int,
        ) = fit(frameWidth, frameHeight, viewportWidth, viewportHeight) { x, y, w, h ->
            drawer.drawYuv(yuvTextures, texMatrix, frameWidth, frameHeight, viewportX + x, viewportY + y, w, h)
        }

        private inline fun fit(
            frameWidth: Int, frameHeight: Int, width: Int, height: Int, draw: (Int, Int, Int, Int) -> Unit,
        ) {
            val scale = minOf(width.toFloat() / frameWidth, height.toFloat() / frameHeight)
            val w = (frameWidth * scale).toInt()
            val h = (frameHeight * scale).toInt()
            draw((width - w) / 2, (height - h) / 2, w, h)
        }
    }

    private companion object {
        const val TAG = "Lantaw"
        const val MIME = "video/avc"
        const val BITRATE = 4_000_000
        const val IDLE_MS = 100L
    }
}
