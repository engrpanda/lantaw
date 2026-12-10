package app.lantaw.core

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Runs the real server and client against each other over localhost. */
class SignalingTest {
    private val tvEvents = LinkedBlockingQueue<String>()
    private val pairing = PairingManager(MemoryStore())
    private val port = LinkedBlockingQueue<Int>()
    private val clients = mutableListOf<SignalingClient>()
    private lateinit var server: SignalingServer

    @BeforeTest
    fun start() {
        server = SignalingServer("tv-id", "Test TV", pairing, object : SignalingServer.Listener {
            override fun onStarted(port: Int) {
                this@SignalingTest.port.put(port)
            }

            override fun onStartFailed(error: Exception) {
                tvEvents.put("start failed: $error")
            }

            override fun onSenderConnected(deviceName: String) {
                tvEvents.put("connected $deviceName")
            }

            override fun onMessage(message: Message) {
                tvEvents.put("message $message")
            }

            override fun onSenderGone(onPurpose: Boolean) {
                tvEvents.put("gone $onPurpose")
            }
        }, port = 0)
        server.start()
    }

    @AfterTest
    fun stop() {
        clients.forEach { it.close() }
        server.stop()
    }

    private val boundPort by lazy { port.poll(5, TimeUnit.SECONDS) ?: fail("server did not start") }

    private class Phone {
        val events = LinkedBlockingQueue<String>()
        var secret: String? = null

        fun next(): String = events.poll(5, TimeUnit.SECONDS) ?: fail("phone got no event")
    }

    private fun connect(credential: Credential, deviceId: String = "phone-1"): Pair<SignalingClient, Phone> {
        val phone = Phone()
        val client = SignalingClient(
            TvAddress("127.0.0.1", boundPort), deviceId, "Phone $deviceId", credential,
            object : SignalingClient.Listener {
                override fun onPaired(tvId: String, tvName: String, newSecret: String?) {
                    phone.secret = newSecret
                    phone.events.put("paired $tvName")
                }

                override fun onRejected(reason: RejectReason) {
                    phone.events.put("rejected $reason")
                }

                override fun onMessage(message: Message) {
                    phone.events.put("message $message")
                }

                override fun onClosed(onPurpose: Boolean) {
                    phone.events.put("closed $onPurpose")
                }
            },
        )
        clients += client
        client.connect()
        return client to phone
    }

    private fun tv(): String = tvEvents.poll(5, TimeUnit.SECONDS) ?: fail("TV got no event")

    @Test
    fun pairsExchangesMessagesAndReconnectsFromMemory() {
        boundPort
        val (client, phone) = connect(Credential(AuthMethod.PIN, pairing.pin))
        assertEquals("paired Test TV", phone.next())
        assertEquals("connected Phone phone-1", tv())

        client.send(Message.Offer("offer-sdp"))
        assertEquals("message ${Message.Offer("offer-sdp")}", tv())
        server.send(Message.Answer("answer-sdp"))
        assertEquals("message ${Message.Answer("answer-sdp")}", phone.next())

        client.close()
        assertEquals("gone true", tv())

        val (_, again) = connect(Credential(AuthMethod.REMEMBERED, phone.secret!!))
        assertEquals("paired Test TV", again.next())
        assertNull(again.secret)
    }

    @Test
    fun wrongCodeNeverReachesTheTv() {
        boundPort
        val wrong = if (pairing.pin == "0000") "1111" else "0000"
        val (_, phone) = connect(Credential(AuthMethod.PIN, wrong))
        assertEquals("rejected WRONG_CODE", phone.next())
        assertNull(tvEvents.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun secondPhoneCannotTakeOver() {
        boundPort
        val (_, first) = connect(Credential(AuthMethod.PIN, pairing.pin))
        assertEquals("paired Test TV", first.next())
        val pinBefore = pairing.pin
        val (_, second) = connect(Credential(AuthMethod.PIN, pinBefore), "phone-2")
        assertEquals("rejected BUSY", second.next())
        assertEquals(pinBefore, pairing.pin)
    }

    @Test
    fun tvUserCanDisconnect() {
        boundPort
        val (_, phone) = connect(Credential(AuthMethod.PIN, pairing.pin))
        assertEquals("paired Test TV", phone.next())
        assertTrue(tv().startsWith("connected"))
        server.disconnectSender()
        assertEquals("closed true", phone.next())
        assertEquals("gone true", tv())
    }

    @Test
    fun unreachableTvReportsClosed() {
        val phone = LinkedBlockingQueue<String>()
        SignalingClient(
            TvAddress("127.0.0.1", 1), "id", "n", Credential(AuthMethod.PIN, "0000"),
            object : SignalingClient.Listener {
                override fun onPaired(tvId: String, tvName: String, newSecret: String?) = Unit
                override fun onRejected(reason: RejectReason) = Unit
                override fun onMessage(message: Message) = Unit
                override fun onClosed(onPurpose: Boolean) {
                    phone.put("closed $onPurpose")
                }
            },
        ).connect()
        assertEquals("closed false", phone.poll(10, TimeUnit.SECONDS))
    }
}
