package app.lantaw.core

import org.java_websocket.exceptions.WebsocketNotConnectedException
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import java.net.URI

/** What the phone uses to prove itself to the TV. */
data class Credential(val method: AuthMethod, val value: String)

/**
 * The phone side of the connection. One instance is one attempt.
 * Listener calls arrive on network threads.
 */
class SignalingClient(
    address: TvAddress,
    private val deviceId: String,
    private val deviceName: String,
    private val credential: Credential,
    private val listener: Listener,
) {
    interface Listener {
        /** Paired. [newSecret] is non-null after a fresh PIN or QR pairing and should be saved. */
        fun onPaired(tvId: String, tvName: String, newSecret: String?)
        fun onRejected(reason: RejectReason)
        fun onMessage(message: Message)

        /** [onPurpose] means the TV ended the session; do not reconnect. */
        fun onClosed(onPurpose: Boolean)
    }

    private var tvId = ""
    private var tvName = ""
    @Volatile private var finished = false

    private val socket = object : WebSocketClient(URI("ws://${address.host}:${address.port}")) {
        override fun onOpen(handshake: ServerHandshake) = Unit

        override fun onMessage(text: String) = handle(text)

        override fun onClose(code: Int, reason: String?, remote: Boolean) = finish { listener.onClosed(false) }

        override fun onError(ex: Exception) = Unit // onClose always follows.
    }.apply { connectionLostTimeout = 10 }

    fun connect() = socket.connect()

    fun send(message: Message) {
        try {
            if (socket.isOpen) socket.send(message.encode())
        } catch (e: WebsocketNotConnectedException) {
            // It closed just now; onClose reports that.
        }
    }

    /** Ends the session without further callbacks. */
    fun close() {
        finished = true
        send(Message.Bye)
        socket.close()
    }

    private fun handle(text: String) {
        if (finished) return
        when (val message = Message.decode(text)) {
            is Message.Challenge -> {
                if (message.version != Protocol.VERSION) {
                    reject(RejectReason.BAD_VERSION)
                    return
                }
                tvId = message.tvId
                tvName = message.tvName
                val proof = if (credential.method == AuthMethod.REMEMBERED) {
                    Secrets.proof(credential.value, message.nonce)
                } else {
                    credential.value
                }
                send(Message.Hello(deviceId, deviceName, credential.method, proof))
            }
            is Message.Welcome -> listener.onPaired(tvId, tvName, message.secret)
            is Message.Rejected -> reject(message.reason)
            Message.Bye -> {
                finish { listener.onClosed(true) }
                socket.close()
            }
            is Message.Answer, is Message.Ice -> listener.onMessage(message)
            else -> Unit
        }
    }

    private fun reject(reason: RejectReason) {
        finish { listener.onRejected(reason) }
        socket.close()
    }

    private fun finish(callback: () -> Unit) {
        synchronized(this) {
            if (finished) return
            finished = true
        }
        callback()
    }
}
