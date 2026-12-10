package app.lantaw.core

import org.java_websocket.WebSocket
import org.java_websocket.exceptions.WebsocketNotConnectedException
import org.java_websocket.drafts.Draft_6455
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.util.Timer
import kotlin.concurrent.schedule

/**
 * The TV side of the connection. Lets exactly one authorised phone in at a time;
 * nothing from an unauthorised socket reaches the [Listener].
 *
 * Listener calls arrive on network threads.
 */
class SignalingServer(
    private val tvId: String,
    private val tvName: String,
    private val pairing: PairingManager,
    private val listener: Listener,
    port: Int = Protocol.DEFAULT_PORT,
    private val helloTimeoutMs: Long = 10_000L,
) {
    interface Listener {
        fun onStarted(port: Int)
        fun onStartFailed(error: Exception)
        fun onSenderConnected(deviceName: String)
        fun onMessage(message: Message)

        /** [onPurpose] is false when the network dropped and the phone may come back. */
        fun onSenderGone(onPurpose: Boolean)
    }

    private class Client(val nonce: String) {
        var deviceId: String? = null
    }

    private var active: WebSocket? = null
    private val timer = Timer("lantaw-hello-timeout", true)

    private val server = object : WebSocketServer(
        InetSocketAddress(port), 1, listOf(Draft_6455(emptyList(), MAX_FRAME_BYTES)),
    ) {
        private var started = false

        override fun onStart() {
            started = true
            listener.onStarted(this.port)
        }

        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            val client = Client(Secrets.randomHex(16))
            conn.setAttachment(client)
            conn.send(Message.Challenge(tvId, tvName, client.nonce, Protocol.VERSION).encode())
            timer.schedule(helloTimeoutMs) {
                if (client.deviceId == null) conn.close()
            }
        }

        override fun onMessage(conn: WebSocket, text: String) = handle(conn, text)

        override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
            release(conn, onPurpose = false)
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            // With no connection and before onStart, the port could not be opened.
            if (conn == null && !started) listener.onStartFailed(ex)
        }
    }.apply {
        isReuseAddr = true
        connectionLostTimeout = 10
    }

    fun start() = server.start()

    fun stop() {
        disconnectSender()
        timer.cancel()
        server.stop(500)
    }

    fun send(message: Message) {
        val conn = synchronized(this) { active } ?: return
        sendIfOpen(conn, message)
    }

    private fun sendIfOpen(conn: WebSocket, message: Message) {
        try {
            if (conn.isOpen) conn.send(message.encode())
        } catch (e: WebsocketNotConnectedException) {
            // It closed just now; onClose reports that.
        }
    }

    /** The TV user pressed Disconnect. */
    fun disconnectSender() {
        val conn = synchronized(this) { active } ?: return
        sendIfOpen(conn, Message.Bye)
        release(conn, onPurpose = true)
        conn.close()
    }

    private fun handle(conn: WebSocket, text: String) {
        val client = conn.getAttachment<Client>() ?: return
        val message = Message.decode(text)

        if (client.deviceId == null) {
            if (message is Message.Hello) authenticate(conn, client, message) else conn.close()
            return
        }
        if (synchronized(this) { active } !== conn) return
        when (message) {
            Message.Bye -> {
                release(conn, onPurpose = true)
                conn.close()
            }
            is Message.Offer, is Message.Ice, is Message.Board -> listener.onMessage(message)
            else -> Unit
        }
    }

    private fun authenticate(conn: WebSocket, client: Client, hello: Message.Hello) {
        var replaced: WebSocket? = null
        val result = synchronized(this) {
            val current = active?.getAttachment<Client>()?.deviceId
            // Check "busy" first so a refused phone does not use up the code.
            if (current != null && current != hello.deviceId) {
                AuthResult.Denied(RejectReason.BUSY)
            } else {
                pairing.authenticate(hello, client.nonce).also {
                    if (it is AuthResult.Accepted) {
                        client.deviceId = hello.deviceId
                        replaced = active
                        active = conn
                    }
                }
            }
        }
        when (result) {
            is AuthResult.Accepted -> {
                // The same phone reconnected before its old socket timed out.
                replaced?.close()
                conn.send(Message.Welcome(result.newSecret).encode())
                listener.onSenderConnected(hello.deviceName)
            }
            is AuthResult.Denied -> {
                conn.send(Message.Rejected(result.reason).encode())
                conn.close()
            }
        }
    }

    private fun release(conn: WebSocket, onPurpose: Boolean) {
        synchronized(this) {
            if (active !== conn) return
            active = null
        }
        listener.onSenderGone(onPurpose)
    }

    private companion object {
        const val MAX_FRAME_BYTES = 128 * 1024
    }
}
