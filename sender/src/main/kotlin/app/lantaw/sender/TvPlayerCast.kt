package app.lantaw.sender

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import app.lantaw.core.Dlna
import app.lantaw.core.DlnaTv
import app.lantaw.core.LiveStreamServer
import app.lantaw.core.localIpAddress
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.Executors

/**
 * Shows the screen using the TV's own video player, for TVs with no app and no
 * usable browser. The picture arrives a few seconds late.
 *
 * Create, start and stop on the main thread; [onState] is called there.
 */
class TvPlayerCast(
    private val stream: ScreenStream,
    private val tv: DlnaTv,
    private val onState: (CastState) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    /** Everything that talks to the TV runs here, in order. */
    private val network = Executors.newSingleThreadExecutor()
    private var server: LiveStreamServer? = null
    private var encoder: H264Encoder? = null
    private var stopped = false
    private var playing = false
    private var lastWatchedAt = 0L

    private val watch = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if ((server?.viewers ?: 0) > 0) {
                lastWatchedAt = now
                if (!playing) {
                    playing = true
                    onState(CastState.TvPlaying(tv.name))
                }
            } else if (now - lastWatchedAt > if (playing) GONE_MS else START_MS) {
                // Either the TV never fetched the video, or someone stopped it with the remote.
                onState(CastState.Failed(if (playing) R.string.error_tv_stopped else R.string.error_tv_refused))
                return
            }
            main.postDelayed(this, 1_000)
        }
    }

    fun start() {
        onState(CastState.Connecting(tv.name))
        lastWatchedAt = SystemClock.elapsedRealtime()
        network.execute {
            try {
                val here = localIpAddress() ?: throw IOException("Not on a network")
                val live = LiveStreamServer(InetAddress.getByName(tv.host))
                live.start()
                main.post { begin(live, "http://$here:${live.port}${live.path}") }
            } catch (e: IOException) {
                fail(e)
            }
        }
    }

    private fun begin(live: LiveStreamServer, url: String) {
        if (stopped) {
            live.stop()
            return
        }
        server = live
        // A landscape picture is what TV players expect, even from an upright phone.
        encoder = H264Encoder(stream, WIDTH, HEIGHT, letterbox = true, output = object : H264Encoder.Output {
            private var startUs = -1L

            override fun onFormat(sps: ByteArray, pps: ByteArray) = live.configure(sps, pps)

            override fun onFrame(frame: ByteArray, timeUs: Long, keyframe: Boolean) {
                if (startUs < 0) startUs = timeUs
                live.send(frame, timeUs - startUs, keyframe)
            }
        })
        network.execute {
            try {
                Dlna.play(tv, url)
            } catch (e: IOException) {
                fail(e)
            }
        }
        main.postDelayed(watch, 1_000)
    }

    private fun fail(e: IOException) {
        Log.e(TAG, "TV player failed", e)
        main.post { if (!stopped) onState(CastState.Failed(R.string.error_tv_refused)) }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        main.removeCallbacks(watch)
        encoder?.stop()
        encoder = null
        server?.stop()
        server = null
        network.execute {
            try {
                Dlna.stop(tv)
            } catch (e: IOException) {
                Log.w(TAG, "Could not tell the TV to stop", e)
            }
        }
        network.shutdown()
    }

    private companion object {
        const val TAG = "Lantaw"
        const val WIDTH = 1280
        const val HEIGHT = 720
        const val START_MS = 25_000L
        const val GONE_MS = 10_000L
    }
}
