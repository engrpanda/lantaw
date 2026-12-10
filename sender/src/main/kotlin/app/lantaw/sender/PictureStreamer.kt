package app.lantaw.sender

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import app.lantaw.core.WebHost
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * "Basic" mode: sends the screen as JPEG pictures, up to about 10 a second.
 * Starts on creation.
 */
class PictureStreamer(private val stream: ScreenStream, private val host: WebHost) : VideoSink {
    private val thread = HandlerThread("LantawPictures").apply { start() }
    private val handler = Handler(thread.looper)
    private val busy = AtomicBoolean(false)
    private var lastSentAt = 0L

    init {
        stream.addSink(this)
    }

    override fun onFrame(frame: VideoFrame) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSentAt < MIN_INTERVAL_MS || !busy.compareAndSet(false, true)) return
        lastSentAt = now
        frame.retain()
        handler.post {
            try {
                host.sendPicture(toJpeg(frame.buffer))
            } finally {
                frame.release()
                busy.set(false)
            }
        }
    }

    fun stop() {
        stream.removeSink(this)
        // Let a picture in progress finish before the screen capture is torn down.
        thread.quitSafely()
        thread.join()
    }

    private fun toJpeg(source: VideoFrame.Buffer): ByteArray {
        val scale = minOf(1f, MAX_SIDE.toFloat() / max(source.width, source.height))
        val width = (source.width * scale).roundToInt() / 2 * 2
        val height = (source.height * scale).roundToInt() / 2 * 2
        val scaled = source.cropAndScale(0, 0, source.width, source.height, width, height)
        val yuv = checkNotNull(scaled.toI420())
        scaled.release()

        // Android's JPEG encoder wants NV21: all of Y, then V and U interleaved.
        val nv21 = ByteArray(width * height * 3 / 2)
        val y = yuv.dataY
        for (row in 0 until height) {
            y.position(row * yuv.strideY)
            y.get(nv21, row * width, width)
        }
        for (i in 0 until width * height) nv21[i] = FULL_Y[nv21[i].toInt() and 0xff]
        var out = width * height
        val u = yuv.dataU
        val v = yuv.dataV
        for (row in 0 until height / 2) {
            for (column in 0 until width / 2) {
                nv21[out++] = FULL_C[v.get(row * yuv.strideV + column).toInt() and 0xff]
                nv21[out++] = FULL_C[u.get(row * yuv.strideU + column).toInt() and 0xff]
            }
        }
        yuv.release()

        val jpeg = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, width, height, null)
            .compressToJpeg(Rect(0, 0, width, height), QUALITY, jpeg)
        return jpeg.toByteArray()
    }

    private companion object {
        const val MIN_INTERVAL_MS = 100L
        const val MAX_SIDE = 960
        const val QUALITY = 60

        // Video colours use a narrower range than JPEG does; without stretching them
        // the picture looks washed out.
        val FULL_Y = ByteArray(256) { ((it - 16) * 255 / 219).coerceIn(0, 255).toByte() }
        val FULL_C = ByteArray(256) { ((it - 128) * 255 / 224 + 128).coerceIn(0, 255).toByte() }
    }
}
