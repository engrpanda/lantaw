package app.lantaw.receiver

import android.content.Context
import android.media.AudioAttributes
import android.util.Log
import app.lantaw.core.Message
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule

/**
 * Receives the phone's picture and sound. All methods must be called on the main thread;
 * [send] and [onVideoFailed] may be called from WebRTC threads.
 */
class TvPeer(
    context: Context,
    egl: EglBase,
    private val screen: VideoSink,
    private val send: (Message) -> Unit,
    private val onVideoFailed: () -> Unit,
) {
    private val factory: PeerConnectionFactory
    private val speaker: JavaAudioDeviceModule
    private var connection: PeerConnection? = null
    private val pendingCandidates = mutableListOf<IceCandidate>()
    private var remoteSet = false

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions(),
        )
        // Played like a film, so the TV's normal volume buttons work.
        speaker = JavaAudioDeviceModule.builder(context.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            .createAudioDeviceModule()
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(speaker)
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun onOffer(sdp: String) {
        close()
        // No STUN or TURN servers: everything stays on the local network.
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val pc = factory.createPeerConnection(config, observer) ?: return onVideoFailed()
        connection = pc
        pc.setRemoteDescription(
            sdpObserver { answer(pc) },
            SessionDescription(SessionDescription.Type.OFFER, sdp),
        )
        remoteSet = true
        pendingCandidates.forEach { pc.addIceCandidate(it) }
        pendingCandidates.clear()
    }

    fun onCandidate(ice: Message.Ice) {
        val candidate = IceCandidate(ice.sdpMid, ice.sdpMLineIndex, ice.candidate)
        val pc = connection
        if (pc != null && remoteSet) pc.addIceCandidate(candidate) else pendingCandidates.add(candidate)
    }

    /** Ends the current stream but keeps the factory for the next one. */
    fun close() {
        connection?.dispose()
        connection = null
        remoteSet = false
    }

    fun release() {
        close()
        factory.dispose()
        speaker.release()
    }

    private fun answer(pc: PeerConnection) {
        pc.createAnswer(
            object : SimpleSdpObserver() {
                override fun onCreateSuccess(description: SessionDescription) {
                    pc.setLocalDescription(sdpObserver {}, description)
                    send(Message.Answer(description.description))
                }

                override fun onCreateFailure(error: String) = fail(error)
            },
            MediaConstraints(),
        )
    }

    private fun sdpObserver(onSet: () -> Unit) = object : SimpleSdpObserver() {
        override fun onSetSuccess() = onSet()
        override fun onSetFailure(error: String) = fail(error)
    }

    private fun fail(error: String) {
        Log.w(TAG, "Session description failed: $error")
        onVideoFailed()
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String) = Unit
        override fun onSetFailure(error: String) = Unit
    }

    private val observer = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            send(Message.Ice(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp))
        }

        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
            (receiver.track() as? VideoTrack)?.addSink(screen)
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            Log.i(TAG, "Connection: $newState")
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

    private companion object {
        const val TAG = "LantawTv"
    }
}
