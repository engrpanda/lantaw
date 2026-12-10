package app.lantaw.sender

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.lantaw.core.Message
import app.lantaw.core.PairingManager
import app.lantaw.core.SecretStore
import app.lantaw.core.ViewMode
import app.lantaw.core.WebHost
import app.lantaw.core.localIpAddress
import java.io.IOException

/**
 * Casting to a web browser: the phone serves the receiver page and streams to
 * whichever way the browser can play. Main thread only.
 */
class BrowserCast(
    context: Context,
    private val stream: ScreenStream,
    private val onState: (CastState) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val assets = context.applicationContext.assets
    private val pairing = PairingManager(MemoryStore())
    private var host: WebHost? = null
    private var mode: ViewMode? = null
    private var video: H264Streamer? = null
    private var pictures: PictureStreamer? = null
    private var stopped = false

    /** Redraws the code when it expires, and the address if the Wi-Fi changes. */
    private val tick = object : Runnable {
        override fun run() {
            pairing.refreshIfExpired()
            if (mode == null) showWaiting()
            main.postDelayed(this, 5_000)
        }
    }

    /** @throws IOException if the web server cannot start. */
    fun start() {
        val server = WebHost({ name -> assets.open("web/$name").use { it.readBytes() } }, pairing, listener)
        server.start()
        host = server
        // Like turning the phone: the compatible video has a fixed shape.
        Classroom.onVideoSourceChanged = { if (!stopped) onRotated() }
        pairing.onCodeChanged = { main.post { if (!stopped && mode == null) showWaiting() } }
        main.post(tick)
    }

    fun stop() {
        stopped = true
        Classroom.onVideoSourceChanged = null
        main.removeCallbacks(tick)
        stopStreaming()
        host?.stop()
        host = null
    }

    /** The picture changed shape: the compatible video is fixed, so start it again. */
    fun onRotated() {
        if (mode == ViewMode.COMPATIBLE) startStreaming(ViewMode.COMPATIBLE)
    }

    private val listener = object : WebHost.Listener {
        override fun onViewer(mode: ViewMode) = onMain { startStreaming(mode) }

        override fun onViewerGone() = onMain {
            stopStreaming()
            showWaiting()
        }

        override fun onMessage(message: Message) = onMain {
            when (message) {
                is Message.Answer -> stream.onAnswer(message.sdp)
                is Message.Ice -> stream.onCandidate(message)
                else -> Unit
            }
        }
    }

    private fun startStreaming(next: ViewMode) {
        val host = host ?: return
        stopStreaming()
        mode = next
        Log.i(TAG, "Browser viewer: $next")
        try {
            when (next) {
                // The browser reports success or gives up by itself.
                ViewMode.SMOOTH -> stream.connect(send = { host.send(it) }, onConnection = {})
                ViewMode.COMPATIBLE -> video = H264Streamer(stream, host)
                ViewMode.BASIC -> pictures = PictureStreamer(stream, host)
            }
        } catch (e: RuntimeException) {
            // The browser gives up waiting and tries the next way by itself.
            Log.e(TAG, "Could not start $next", e)
        }
        // The basic picture mode cannot draw the classroom tools.
        if (next != ViewMode.BASIC) Classroom.connect { host.send(Message.Board(it)) }
        onState(CastState.BrowserCasting)
        refreshSoon()
    }

    private fun stopStreaming() {
        mode = null
        Classroom.disconnect()
        video?.stop()
        video = null
        pictures?.stop()
        pictures = null
        stream.disconnect()
    }

    /** A still screen sends nothing, so ask for the current picture again. */
    private fun refreshSoon() {
        for (delay in longArrayOf(200, 1_000)) {
            main.postDelayed({ if (!stopped) stream.refresh() }, delay)
        }
    }

    private fun showWaiting() {
        val port = host?.httpPort ?: return
        val ip = localIpAddress()
        onState(
            if (ip == null) {
                CastState.BrowserWaiting(null, pairing.pin)
            } else {
                CastState.BrowserWaiting("$ip:$port", pairing.pin)
            },
        )
    }

    private fun onMain(block: () -> Unit) {
        main.post { if (!stopped) block() }
    }

    /** Browser pairings last only as long as this session. */
    private class MemoryStore : SecretStore {
        private val secrets = HashMap<String, String>()
        override fun get(deviceId: String) = secrets[deviceId]
        override fun put(deviceId: String, secret: String) {
            secrets[deviceId] = secret
        }
    }

    private companion object {
        const val TAG = "Lantaw"
    }
}
