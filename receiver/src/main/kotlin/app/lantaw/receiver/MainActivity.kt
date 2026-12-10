package app.lantaw.receiver

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import app.lantaw.board.BoardView
import app.lantaw.core.Message
import app.lantaw.core.PairingLink
import app.lantaw.core.PairingManager
import app.lantaw.core.Protocol
import app.lantaw.core.SignalingServer
import app.lantaw.core.TvAddress
import app.lantaw.core.localIpAddress
import app.lantaw.update.Updater
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/** The whole TV app: a "ready" screen with the pairing code, and full-screen video. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    private lateinit var identity: TvIdentity
    private lateinit var pairing: PairingManager
    private lateinit var egl: EglBase
    private lateinit var video: SurfaceViewRenderer
    private lateinit var peer: TvPeer

    private var server: SignalingServer? = null
    private var port = 0
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var senderName: String? = null
    private var startFailed = false
    private var shownQr = ""

    /** Redraws the code when it expires and picks up Wi-Fi changes. */
    private val tick = object : Runnable {
        override fun run() {
            pairing.refreshIfExpired()
            showReadyDetails()
            main.postDelayed(this, 5_000)
        }
    }

    private val giveUpOnSender = Runnable { endSession() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        identity = TvIdentity(this)
        pairing = PairingManager(identity)
        pairing.onCodeChanged = { main.post { showReadyDetails() } }

        egl = EglBase.create()
        video = findViewById(R.id.video)
        video.init(egl.eglBaseContext, null)
        video.setEnableHardwareScaler(true)
        // Show the whole phone screen, with black bars, instead of cropping it.
        video.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        peer = TvPeer(
            this, egl, video,
            send = { server?.send(it) },
            onVideoFailed = { main.post { server?.disconnectSender() } },
        )

        view<TextView>(R.id.tv_name).text = identity.name
        view<Button>(R.id.keep_watching).setOnClickListener { showMenu(false) }
        view<Button>(R.id.disconnect).setOnClickListener { server?.disconnectSender() }
        video.setOnClickListener { showMenu(true) }
    }

    override fun onStart() {
        super.onStart()
        startServer()
        main.post(tick)
        // Never over a lesson: only while waiting for a phone.
        Updater(this, "Lantaw-TV.apk", Updater.Texts(
                R.string.update_title, R.string.update_message, R.string.update_now,
                R.string.update_later, R.string.update_downloading, R.string.update_failed, R.string.update_allow,
            )).check { senderName == null }
    }

    override fun onStop() {
        main.removeCallbacks(tick)
        stopServer()
        super.onStop()
    }

    override fun onDestroy() {
        peer.release()
        video.release()
        egl.release()
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val menuOpen = view<View>(R.id.menu).visibility == View.VISIBLE
        if (senderName != null && !menuOpen &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
        ) {
            showMenu(true)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            view<View>(R.id.menu).visibility == View.VISIBLE -> showMenu(false)
            senderName != null -> showMenu(true)
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun startServer() {
        startFailed = false
        server = SignalingServer(identity.id, identity.name, pairing, serverListener).also { it.start() }
    }

    private fun stopServer() {
        unregisterService()
        server?.stop()
        server = null
        port = 0
        endSession()
    }

    private val serverListener = object : SignalingServer.Listener {
        override fun onStarted(port: Int) = onMain {
            this@MainActivity.port = port
            registerService(port)
            showReadyDetails()
        }

        override fun onStartFailed(error: Exception) = onMain {
            Log.e(TAG, "Could not open port", error)
            startFailed = true
            showReadyDetails()
        }

        override fun onSenderConnected(deviceName: String) = onMain {
            main.removeCallbacks(giveUpOnSender)
            peer.close()
            senderName = deviceName
            view<TextView>(R.id.status).text = getString(R.string.connecting, deviceName)
            view<TextView>(R.id.connected_device).text = getString(R.string.connected_device, deviceName)
            video.clearImage()
            resetBoard()
            view<View>(R.id.ready_screen).visibility = View.GONE
            view<View>(R.id.hint).visibility = View.VISIBLE
            main.postDelayed({ view<View>(R.id.hint).visibility = View.GONE }, 5_000)
        }

        override fun onMessage(message: Message) = onMain {
            when (message) {
                is Message.Offer -> peer.onOffer(message.sdp)
                is Message.Ice -> peer.onCandidate(message)
                is Message.Board -> view<BoardView>(R.id.board).apply {
                    state.apply(message.json)
                    refresh()
                }
                else -> Unit
            }
        }

        override fun onSenderGone(onPurpose: Boolean) = onMain {
            if (onPurpose) {
                endSession()
            } else {
                // Give the phone time to reconnect before going back to the ready screen.
                peer.close()
                view<View>(R.id.ready_screen).visibility = View.VISIBLE
                view<TextView>(R.id.status).text = getString(R.string.reconnecting)
                main.postDelayed(giveUpOnSender, 20_000)
            }
        }
    }

    private fun endSession() {
        main.removeCallbacks(giveUpOnSender)
        senderName = null
        peer.close()
        resetBoard()
        showMenu(false)
        view<View>(R.id.hint).visibility = View.GONE
        view<View>(R.id.ready_screen).visibility = View.VISIBLE
        view<TextView>(R.id.status).text = getString(R.string.waiting)
        showReadyDetails()
    }

    private fun resetBoard() = view<BoardView>(R.id.board).run {
        state.reset()
        refresh()
    }

    private fun showReadyDetails() {
        view<TextView>(R.id.pin).text = pairing.pin
        val ip = localIpAddress()
        val ready = ip != null && port != 0 && !startFailed
        view<View>(R.id.qr_panel).visibility = if (ready) View.VISIBLE else View.GONE
        view<TextView>(R.id.address).text =
            if (ready) getString(R.string.tv_address, TvAddress(ip!!, port).toString()) else ""

        val status = view<TextView>(R.id.status)
        when {
            startFailed -> status.text = getString(R.string.start_failed)
            ip == null -> status.text = getString(R.string.no_wifi)
            senderName == null -> status.text = getString(R.string.waiting)
        }

        if (ready) {
            val link = PairingLink(TvAddress(ip!!, port), pairing.qrToken, identity.id, identity.name).encode()
            if (link != shownQr) {
                view<ImageView>(R.id.qr).setImageBitmap(qrBitmap(link))
                shownQr = link
            }
        }
    }

    private fun showMenu(show: Boolean) {
        view<View>(R.id.menu).visibility = if (show) View.VISIBLE else View.GONE
        if (show) view<Button>(R.id.keep_watching).requestFocus()
    }

    /** Lets phones find this TV without typing its address. */
    private fun registerService(port: Int) {
        val info = NsdServiceInfo().apply {
            serviceName = identity.name
            serviceType = Protocol.SERVICE_TYPE
            setPort(port)
            setAttribute("id", identity.id)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {
                Log.w(TAG, "Discovery unavailable: $error")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) = Unit
        }
        nsd().registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        nsdListener = listener
    }

    private fun unregisterService() {
        val listener = nsdListener ?: return
        nsdListener = null
        try {
            nsd().unregisterService(listener)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Discovery was not registered", e)
        }
    }

    private fun nsd() = getSystemService(Context.NSD_SERVICE) as NsdManager

    private fun qrBitmap(text: String): Bitmap {
        val size = 440
        val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size) { if (bits.get(it % size, it / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
    }

    /** Runs server callbacks on the main thread, ignoring any that arrive after the server stopped. */
    private fun onMain(block: () -> Unit) {
        val current = server
        main.post { if (current != null && current === server) block() }
    }

    private fun <T : View> view(id: Int): T = findViewById(id)

    private companion object {
        const val TAG = "LantawTv"
    }
}
