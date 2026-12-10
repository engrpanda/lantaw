package app.lantaw.sender

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import app.lantaw.core.Message
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Captures the screen (and, when allowed, the phone's sound) and sends it over
 * WebRTC. The capture lasts as long as this
 * object; [connect] can be called again to reconnect without asking the user again.
 *
 * Call from the main thread. [send] and [onConnection] are called from WebRTC threads.
 */
class ScreenStream(
    private val context: Context,
    permission: Intent,
    onCaptureEnded: () -> Unit,
) {
    private val egl = EglBase.create()
    private val factory: PeerConnectionFactory
    private val capturer: ScreenCapturerAndroid
    private val textureHelper: SurfaceTextureHelper
    private val track: VideoTrack
    private val source: VideoSource
    private val sound: PhoneSound?
    private var soundSource: AudioSource? = null
    private var soundTrack: AudioTrack? = null
    /** While set, the camera's picture is sent instead of the screen's. */
    @Volatile private var camera: DocumentCamera? = null
    private var connection: PeerConnection? = null
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private var remoteSet = false

    private val main = Handler(Looper.getMainLooper())

    /**
     * A still screen produces no frames, so a viewer that has just connected (or lost
     * a packet) would stay blank. While connected, keep sending the current picture.
     */
    private val keepSending = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, STILL_FRAME_MS)
        }
    }

    /** Width and height of the captured picture. */
    var size: Pair<Int, Int>
        private set

    val eglContext: EglBase.Context get() = egl.eglBaseContext

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions(),
        )
        sound = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && PhoneSound.allowed(context)) {
            PhoneSound(context)
        } else {
            null
        }
        factory = PeerConnectionFactory.builder()
            .apply { sound?.let { setAudioDeviceModule(it.module) } }
            // Hardware H.264, baseline profile: the widest TV decoder support.
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, false))
            .createPeerConnectionFactory()

        capturer = ScreenCapturerAndroid(permission, object : MediaProjection.Callback() {
            override fun onStop() = onCaptureEnded()
        })
        textureHelper = SurfaceTextureHelper.create("LantawCapture", egl.eglBaseContext)
        source = factory.createVideoSource(true)
        capturer.initialize(textureHelper, context.applicationContext, restamped(source.capturerObserver))
        size = captureSize()
        capturer.startCapture(size.first, size.second, FPS)
        track = factory.createVideoTrack("screen", source)
        if (sound != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            capturer.mediaProjection?.let { sound.start(it) }
            // This is music and video, not a phone call: leave it as it is.
            val untouched = MediaConstraints()
            for (filter in VOICE_FILTERS) {
                untouched.mandatory.add(MediaConstraints.KeyValuePair(filter, "false"))
            }
            soundSource = factory.createAudioSource(untouched)
            soundTrack = factory.createAudioTrack("sound", soundSource)
        }
    }

    /** Starts a new connection and produces an offer for the TV. */
    fun connect(send: (Message) -> Unit, onConnection: (PeerConnection.PeerConnectionState) -> Unit) {
        disconnect()
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val pc = checkNotNull(factory.createPeerConnection(config, observer(send, onConnection)))
        connection = pc
        main.postDelayed(keepSending, STILL_FRAME_MS)

        // Picture and sound share one stream, so the receiver plays them together.
        val sendOnly = RtpTransceiver.RtpTransceiverInit(
            RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf(STREAM),
        )
        val transceiver = pc.addTransceiver(track, sendOnly)
        preferH264(transceiver)
        soundTrack?.let { audio ->
            val sender = pc.addTransceiver(audio, sendOnly).sender
            val parameters = sender.parameters
            parameters.encodings.forEach { it.maxBitrateBps = SOUND_BITRATE }
            sender.parameters = parameters
        }
        val sender = transceiver.sender
        val parameters = sender.parameters
        // When Wi-Fi is weak, lower both resolution and frame rate.
        parameters.degradationPreference = RtpParameters.DegradationPreference.BALANCED
        parameters.encodings.forEach {
            it.maxBitrateBps = MAX_BITRATE
            it.maxFramerate = FPS
        }
        sender.parameters = parameters

        pc.createOffer(
            object : LoggingSdpObserver() {
                override fun onCreateSuccess(description: SessionDescription) {
                    pc.setLocalDescription(LoggingSdpObserver(), description)
                    send(Message.Offer(description.description))
                }
            },
            MediaConstraints(),
        )
    }

    fun onAnswer(sdp: String) {
        val pc = connection ?: return
        pc.setRemoteDescription(LoggingSdpObserver(), SessionDescription(SessionDescription.Type.ANSWER, sdp))
        remoteSet = true
        pendingCandidates.forEach { pc.addIceCandidate(it) }
        pendingCandidates.clear()
    }

    fun onCandidate(ice: Message.Ice) {
        val candidate = IceCandidate(ice.sdpMid, ice.sdpMLineIndex, ice.candidate)
        val pc = connection
        if (pc != null && remoteSet) pc.addIceCandidate(candidate) else pendingCandidates.add(candidate)
    }

    /** Follows the phone between portrait and landscape. True if the shape changed. */
    fun onRotated(): Boolean {
        val next = captureSize()
        if (next == size) return false
        size = next
        capturer.changeCaptureFormat(next.first, next.second, FPS)
        return true
    }

    /** Width and height of whatever is being sent now. */
    val videoSize: Pair<Int, Int>
        get() = if (camera != null) DocumentCamera.WIDTH to DocumentCamera.HEIGHT else size

    /** @throws RuntimeException if the camera cannot be used. */
    fun startCamera(onError: () -> Unit): DocumentCamera {
        stopCamera()
        return DocumentCamera(context, egl.eglBaseContext, source.capturerObserver, onError).also { camera = it }
    }

    fun stopCamera() {
        val current = camera ?: return
        current.stop()
        camera = null
        refresh()
    }

    fun addSink(sink: VideoSink) = track.addSink(sink)

    fun removeSink(sink: VideoSink) = track.removeSink(sink)

    /** Delivers the current picture again, even if it has not changed. */
    fun refresh() {
        camera?.refresh() ?: textureHelper.forceFrame()
    }

    fun disconnect() {
        main.removeCallbacks(keepSending)
        connection?.dispose()
        connection = null
        remoteSet = false
        pendingCandidates.clear()
    }

    fun release() {
        disconnect()
        stopCamera()
        capturer.stopCapture()
        capturer.dispose()
        track.dispose()
        soundTrack?.dispose()
        soundSource?.dispose()
        textureHelper.dispose()
        factory.dispose()
        if (sound != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) sound.release()
        egl.release()
    }

    /**
     * A repeated picture keeps its original capture time, and WebRTC throws away
     * frames whose time does not move forward. So stamp each one as it arrives.
     */
    private fun restamped(target: CapturerObserver) = object : CapturerObserver by target {
        override fun onFrameCaptured(frame: VideoFrame) {
            if (camera != null) return
            target.onFrameCaptured(VideoFrame(frame.buffer, frame.rotation, System.nanoTime()))
        }
    }

    /** The screen's shape, scaled so the long side is at most 1920 pixels. */
    @Suppress("DEPRECATION")
    private fun captureSize(): Pair<Int, Int> {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = DisplayMetrics().also { display.getRealMetrics(it) }
        val scale = minOf(1f, MAX_SIDE.toFloat() / max(metrics.widthPixels, metrics.heightPixels))
        // Video encoders want dimensions that are multiples of 16 or at least even.
        fun fit(pixels: Int) = (pixels * scale).roundToInt() / 16 * 16
        return fit(metrics.widthPixels) to fit(metrics.heightPixels)
    }

    private fun preferH264(transceiver: RtpTransceiver) {
        val codecs = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO).codecs
        // A stable sort: H.264 first, everything else stays as a fallback.
        transceiver.setCodecPreferences(codecs.sortedByDescending { it.name.equals("H264", ignoreCase = true) })
    }

    private fun observer(
        send: (Message) -> Unit,
        onConnection: (PeerConnection.PeerConnectionState) -> Unit,
    ) = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            send(Message.Ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp))
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            Log.i(TAG, "Connection: $newState")
            onConnection(newState)
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
        override fun onAddStream(stream: MediaStream) = Unit
        override fun onRemoveStream(stream: MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) = Unit
        override fun onRenegotiationNeeded() = Unit
    }

    private open class LoggingSdpObserver : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String) {
            Log.w(TAG, "Could not create offer: $error")
        }

        override fun onSetFailure(error: String) {
            Log.w(TAG, "Could not apply session: $error")
        }
    }

    private companion object {
        const val TAG = "Lantaw"
        const val FPS = 30
        const val STILL_FRAME_MS = 500L
        const val MAX_SIDE = 1920
        const val MAX_BITRATE = 8_000_000
        const val SOUND_BITRATE = 96_000
        const val STREAM = "lantaw"
        val VOICE_FILTERS =
            listOf("googEchoCancellation", "googAutoGainControl", "googNoiseSuppression", "googHighpassFilter")
    }
}
