package app.lantaw.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryStore : SecretStore {
    private val map = HashMap<String, String>()
    override fun get(deviceId: String) = map[deviceId]
    override fun put(deviceId: String, secret: String) {
        map[deviceId] = secret
    }
}

class PairingTest {
    private var now = 1_000_000L
    private val pairing = PairingManager(MemoryStore(), clock = { now })

    private fun hello(method: AuthMethod, proof: String, device: String = "phone-1") =
        Message.Hello(device, "My Phone", method, proof)

    private fun wrongPin() = if (pairing.pin == "0000") "1111" else "0000"

    private fun assertDenied(reason: RejectReason, result: AuthResult) =
        assertEquals(AuthResult.Denied(reason), result)

    @Test
    fun correctPinPairsOnlyOnce() {
        val pin = pairing.pin
        val token = pairing.qrToken
        val first = pairing.authenticate(hello(AuthMethod.PIN, pin), "n")
        assertTrue(first is AuthResult.Accepted)
        assertNotNull(first.newSecret)
        assertNotEquals(token, pairing.qrToken)
    }

    @Test
    fun qrTokenPairs() {
        assertTrue(pairing.authenticate(hello(AuthMethod.QR, pairing.qrToken), "n") is AuthResult.Accepted)
    }

    @Test
    fun rememberedPhoneReconnectsWithProofForThisNonceOnly() {
        val paired = pairing.authenticate(hello(AuthMethod.PIN, pairing.pin), "n") as AuthResult.Accepted
        val proof = Secrets.proof(paired.newSecret!!, "nonce-A")
        assertEquals(
            AuthResult.Accepted(null),
            pairing.authenticate(hello(AuthMethod.REMEMBERED, proof), "nonce-A"),
        )
        // A recorded proof cannot be replayed.
        assertDenied(RejectReason.NOT_REMEMBERED, pairing.authenticate(hello(AuthMethod.REMEMBERED, proof), "nonce-B"))
    }

    @Test
    fun unknownPhoneIsNotRemembered() {
        assertDenied(
            RejectReason.NOT_REMEMBERED,
            pairing.authenticate(hello(AuthMethod.REMEMBERED, "abc", "stranger"), "n"),
        )
    }

    @Test
    fun expiredCodeIsRefused() {
        val token = pairing.qrToken
        now += 5 * 60_000L
        assertDenied(RejectReason.WRONG_CODE, pairing.authenticate(hello(AuthMethod.QR, token), "n"))
    }

    @Test
    fun fiveWrongTriesLockPairingThenItRecovers() {
        repeat(4) {
            assertDenied(RejectReason.WRONG_CODE, pairing.authenticate(hello(AuthMethod.PIN, wrongPin()), "n"))
        }
        assertDenied(RejectReason.LOCKED, pairing.authenticate(hello(AuthMethod.PIN, wrongPin()), "n"))
        // Even the right code is refused while locked.
        assertDenied(RejectReason.LOCKED, pairing.authenticate(hello(AuthMethod.PIN, pairing.pin), "n"))
        now += 30_000L
        assertTrue(pairing.authenticate(hello(AuthMethod.PIN, pairing.pin), "n") is AuthResult.Accepted)
    }

    @Test
    fun messagesSurviveEncoding() {
        val messages = listOf(
            Message.Challenge("tv", "Living Room \"TV\"", "abc", 1),
            Message.Hello("id", "Phone", AuthMethod.QR, "proof"),
            Message.Welcome("s"),
            Message.Welcome(null),
            Message.Rejected(RejectReason.BUSY),
            Message.Offer("v=0\r\n"),
            Message.Answer("v=0\r\n"),
            Message.Ice("0", 0, "candidate:1"),
            Message.Bye,
        )
        for (message in messages) assertEquals(message, Message.decode(message.encode()))
    }

    @Test
    fun junkMessagesAreIgnored() {
        assertNull(Message.decode("not json"))
        assertNull(Message.decode("{}"))
        assertNull(Message.decode("{\"type\":\"offer\"}"))
        assertNull(Message.decode("{\"type\":\"nope\"}"))
    }

    @Test
    fun addressParsing() {
        assertEquals(TvAddress("192.168.1.42", 8765), TvAddress.parse(" 192.168.1.42 "))
        assertEquals(TvAddress("192.168.1.42", 9000), TvAddress.parse("192.168.1.42:9000"))
        assertNull(TvAddress.parse(""))
        assertNull(TvAddress.parse("living room"))
        assertNull(TvAddress.parse("192.168.1.42:99999"))
        assertNull(TvAddress.parse("192.168.1.42:abc"))
    }

    @Test
    fun qrLinkRoundTrip() {
        val link = PairingLink(TvAddress("192.168.1.42", 8765), "tok", "tv-id", "John's TV & Box")
        assertEquals(link, PairingLink.parse(link.encode()))
        assertNull(PairingLink.parse("https://example.com"))
        assertNull(PairingLink.parse("lantaw://pair?h=1.2.3.4"))
    }
}
