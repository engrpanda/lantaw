package app.lantaw.sender

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import app.lantaw.core.AuthMethod
import app.lantaw.core.Credential
import app.lantaw.core.DlnaTv
import app.lantaw.core.Message
import app.lantaw.core.RejectReason
import app.lantaw.core.SignalingClient
import app.lantaw.core.TvAddress
import org.webrtc.PeerConnection
import java.io.IOException

/** Where to connect and how to prove we may. */
data class CastTarget(val tvName: String, val address: TvAddress, val credential: Credential)

/**
 * Keeps casting while the user is in other apps. Owns the screen capture and the
 * connection to the TV, and reconnects if the connection drops.
 */
class CastService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var storage: Storage
    private var stream: ScreenStream? = null
    private var client: SignalingClient? = null
    private var target: CastTarget? = null
    private var browser: BrowserCast? = null
    private var player: TvPlayerCast? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** Bumped for every connection attempt so late callbacks from old ones are ignored. */
    private var attempt = 0
    private var hasCast = false
    private var retries = 0
    private var pairedThisAttempt = false

    private val connectTimeout = Runnable { connectionLost() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        storage = Storage(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action !in listOf(ACTION_START, ACTION_BROWSER, ACTION_PLAYER)) {
            finish(CastState.Idle)
            return START_NOT_STICKY
        }
        // Android requires the notification to be up before screen capture starts.
        showNotification()

        val permission: Intent? = intent.parcelable(EXTRA_PERMISSION)
        if (intent.action == ACTION_BROWSER) {
            startBrowser(permission)
            return START_NOT_STICKY
        }
        if (intent.action == ACTION_PLAYER) {
            startPlayer(intent, permission)
            return START_NOT_STICKY
        }
        val address = TvAddress.parse(intent.getStringExtra(EXTRA_ADDRESS).orEmpty())
        val method = AuthMethod.fromWire(intent.getStringExtra(EXTRA_METHOD).orEmpty())
        if (permission == null || address == null || method == null) {
            finish(CastState.Failed(R.string.error_capture))
            return START_NOT_STICKY
        }
        target = CastTarget(
            intent.getStringExtra(EXTRA_NAME).orEmpty(),
            address,
            Credential(method, intent.getStringExtra(EXTRA_PROOF).orEmpty()),
        )
        hasCast = false
        retries = 0

        if (!startCapture(permission)) return START_NOT_STICKY
        connect()
        return START_NOT_STICKY
    }

    private fun startCapture(permission: Intent): Boolean {
        try {
            Classroom.onCastEnding?.invoke()
            stopOutputs()
            stream?.release()
            stream = ScreenStream(this, permission) { main.post { finish(CastState.Idle) } }
            Classroom.stream = stream
        } catch (e: RuntimeException) {
            Log.e(TAG, "Screen capture failed", e)
            finish(CastState.Failed(R.string.error_capture))
            return false
        }
        keepAwake()
        return true
    }

    private fun startBrowser(permission: Intent?) {
        if (permission == null) {
            finish(CastState.Failed(R.string.error_capture))
            return
        }
        if (!startCapture(permission)) return
        val cast = BrowserCast(this, stream!!) { CastState.current = it }
        browser = cast
        try {
            cast.start()
        } catch (e: IOException) {
            Log.e(TAG, "Web server failed", e)
            finish(CastState.Failed(R.string.error_server))
        }
    }

    private fun startPlayer(intent: Intent, permission: Intent?) {
        val controlUrl = intent.getStringExtra(EXTRA_ADDRESS)
        if (permission == null || controlUrl == null) {
            finish(CastState.Failed(R.string.error_capture))
            return
        }
        if (!startCapture(permission)) return
        val tv = DlnaTv(controlUrl, intent.getStringExtra(EXTRA_NAME).orEmpty(), controlUrl)
        player = TvPlayerCast(stream!!, tv) { state ->
            if (state is CastState.Failed) finish(state) else CastState.current = state
        }.also { it.start() }
    }

    /** Stops whatever reads from the screen capture; must happen before releasing it. */
    private fun stopOutputs() {
        browser?.stop()
        browser = null
        player?.stop()
        player = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (stream?.onRotated() == true) browser?.onRotated()
    }

    override fun onDestroy() {
        release()
        // Destroyed by the system while still casting.
        if (CastState.current !is CastState.Failed) CastState.current = CastState.Idle
        super.onDestroy()
    }

    private fun connect() {
        val target = target ?: return
        val mine = ++attempt
        pairedThisAttempt = false
        CastState.current =
            if (hasCast) CastState.Reconnecting(target.tvName) else CastState.Connecting(target.tvName)

        fun onMain(block: () -> Unit) {
            main.post { if (mine == attempt) block() }
        }

        val listener = object : SignalingClient.Listener {
            override fun onPaired(tvId: String, tvName: String, newSecret: String?) = onMain {
                paired(tvId, tvName, newSecret, mine)
            }

            override fun onRejected(reason: RejectReason) = onMain { rejected(reason) }

            override fun onMessage(message: Message) = onMain {
                when (message) {
                    is Message.Answer -> stream?.onAnswer(message.sdp)
                    is Message.Ice -> stream?.onCandidate(message)
                    else -> Unit
                }
            }

            override fun onClosed(onPurpose: Boolean) = onMain {
                if (onPurpose) finish(CastState.Idle) else connectionLost()
            }
        }
        client = SignalingClient(target.address, storage.deviceId, storage.deviceName, target.credential, listener)
            .also { it.connect() }
        main.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
    }

    private fun paired(tvId: String, tvName: String, newSecret: String?, mine: Int) {
        var current = target ?: return
        pairedThisAttempt = true
        // Remember the TV, and use the saved secret from now on: codes work only once.
        val secret = newSecret ?: current.credential.value
        storage.savedTv = SavedTv(tvId, tvName, current.address, secret)
        current = current.copy(tvName = tvName, credential = Credential(AuthMethod.REMEMBERED, secret))
        target = current

        val signaling = client ?: return
        stream?.connect(
            send = { signaling.send(it) },
            onConnection = { state ->
                main.post {
                    if (mine != attempt) return@post
                    when (state) {
                        PeerConnection.PeerConnectionState.CONNECTED -> {
                            main.removeCallbacks(connectTimeout)
                            hasCast = true
                            retries = 0
                            Classroom.connect { signaling.send(Message.Board(it)) }
                            CastState.current = CastState.Casting(current.tvName)
                        }
                        PeerConnection.PeerConnectionState.FAILED -> connectionLost()
                        else -> Unit
                    }
                }
            },
        )
    }

    private fun rejected(reason: RejectReason) {
        if (reason == RejectReason.NOT_REMEMBERED) storage.savedTv = null
        finish(
            CastState.Failed(
                when (reason) {
                    RejectReason.WRONG_CODE -> R.string.error_wrong_code
                    RejectReason.LOCKED -> R.string.error_locked
                    RejectReason.BUSY -> R.string.error_busy
                    RejectReason.NOT_REMEMBERED -> R.string.error_forgotten
                    RejectReason.BAD_VERSION -> R.string.error_version
                },
            ),
        )
    }

    private fun connectionLost() {
        main.removeCallbacks(connectTimeout)
        // If we paired but video never arrived, the network is blocking it.
        val videoBlocked = pairedThisAttempt && !hasCast
        attempt++
        client?.close()
        client = null
        stream?.disconnect()
        Classroom.disconnect()

        if (hasCast && retries < MAX_RETRIES) {
            retries++
            target?.let { CastState.current = CastState.Reconnecting(it.tvName) }
            main.postDelayed({ connect() }, RETRY_DELAY_MS)
        } else {
            finish(CastState.Failed(if (videoBlocked) R.string.error_blocked else R.string.error_unreachable))
        }
    }

    private fun finish(state: CastState) {
        release()
        CastState.current = state
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun release() {
        attempt++
        main.removeCallbacksAndMessages(null)
        client?.close()
        client = null
        Classroom.onCastEnding?.invoke()
        stopOutputs()
        Classroom.end()
        Classroom.stream = null
        stream?.release()
        stream = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /** Keeps the phone's screen on: a phone that sleeps sends a black picture. */
    @Suppress("DEPRECATION")
    private fun keepAwake() {
        if (wakeLock != null) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "lantaw:cast").apply {
            acquire(MAX_CAST_MS)
        }
    }

    private fun showNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val flags = PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, CastService::class.java).setAction(ACTION_STOP), flags,
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            Notification.Builder(this)
        }
        @Suppress("DEPRECATION")
        val notification = builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(0, getString(R.string.stop), stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    @Suppress("DEPRECATION")
    private fun Intent.parcelable(key: String): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(key, Intent::class.java)
        } else {
            getParcelableExtra(key)
        }

    companion object {
        private const val TAG = "Lantaw"
        private const val ACTION_START = "app.lantaw.START"
        private const val ACTION_STOP = "app.lantaw.STOP"
        private const val ACTION_BROWSER = "app.lantaw.BROWSER"
        private const val ACTION_PLAYER = "app.lantaw.PLAYER"
        private const val EXTRA_PERMISSION = "permission"
        private const val EXTRA_NAME = "name"
        private const val EXTRA_ADDRESS = "address"
        private const val EXTRA_METHOD = "method"
        private const val EXTRA_PROOF = "proof"
        private const val CHANNEL = "casting"
        private const val NOTIFICATION_ID = 1
        // Generous: a slow TV can take over 10 seconds on its first connection.
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val RETRY_DELAY_MS = 2_000L
        private const val MAX_RETRIES = 5
        private const val MAX_CAST_MS = 6 * 60 * 60 * 1000L

        /** [permission] is the result of Android's screen capture prompt. */
        fun start(activity: Activity, target: CastTarget, permission: Intent) {
            val intent = Intent(activity, CastService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_PERMISSION, permission)
                .putExtra(EXTRA_NAME, target.tvName)
                .putExtra(EXTRA_ADDRESS, target.address.toString())
                .putExtra(EXTRA_METHOD, target.credential.method.wire)
                .putExtra(EXTRA_PROOF, target.credential.value)
            launch(activity, intent)
        }

        fun startBrowser(activity: Activity, permission: Intent) {
            val intent = Intent(activity, CastService::class.java)
                .setAction(ACTION_BROWSER)
                .putExtra(EXTRA_PERMISSION, permission)
            launch(activity, intent)
        }

        /** Casts to a TV's built-in video player. */
        fun startPlayer(activity: Activity, tv: DlnaTv, permission: Intent) {
            val intent = Intent(activity, CastService::class.java)
                .setAction(ACTION_PLAYER)
                .putExtra(EXTRA_PERMISSION, permission)
                .putExtra(EXTRA_NAME, tv.name)
                .putExtra(EXTRA_ADDRESS, tv.controlUrl)
            launch(activity, intent)
        }

        private fun launch(activity: Activity, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activity.startForegroundService(intent)
            } else {
                activity.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CastService::class.java).setAction(ACTION_STOP))
        }
    }
}
