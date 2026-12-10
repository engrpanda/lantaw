package app.lantaw.core

import java.security.MessageDigest

/** Where the TV keeps the secrets of phones it has paired with. */
interface SecretStore {
    fun get(deviceId: String): String?
    fun put(deviceId: String, secret: String)
}

sealed class AuthResult {
    data class Accepted(val newSecret: String?) : AuthResult()
    data class Denied(val reason: RejectReason) : AuthResult()
}

/**
 * TV-side pairing rules:
 * - the PIN and QR token expire after [codeLifetimeMs] and work only once;
 * - after [maxFailures] wrong tries, pairing locks for [lockMs] and the code changes.
 */
class PairingManager(
    private val store: SecretStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val codeLifetimeMs: Long = 5 * 60_000L,
    private val lockMs: Long = 30_000L,
    private val maxFailures: Int = 5,
) {
    private var pinValue = ""
    private var tokenValue = ""
    private var issuedAt = 0L
    private var failures = 0
    private var lockedUntil = 0L

    /** Called whenever the code changes, so the TV screen can redraw it. */
    var onCodeChanged: (() -> Unit)? = null

    init {
        newCode()
    }

    val pin: String @Synchronized get() = pinValue
    val qrToken: String @Synchronized get() = tokenValue

    @Synchronized
    fun refreshIfExpired() {
        if (clock() - issuedAt >= codeLifetimeMs) newCode()
    }

    @Synchronized
    fun authenticate(hello: Message.Hello, nonce: String): AuthResult {
        if (hello.method == AuthMethod.REMEMBERED) {
            val secret = store.get(hello.deviceId)
            return if (secret != null && same(Secrets.proof(secret, nonce), hello.proof)) {
                AuthResult.Accepted(null)
            } else {
                AuthResult.Denied(RejectReason.NOT_REMEMBERED)
            }
        }

        if (clock() < lockedUntil) return AuthResult.Denied(RejectReason.LOCKED)
        refreshIfExpired()

        val expected = if (hello.method == AuthMethod.PIN) pinValue else tokenValue
        if (!same(expected, hello.proof)) {
            failures++
            if (failures >= maxFailures) {
                failures = 0
                lockedUntil = clock() + lockMs
                newCode()
                return AuthResult.Denied(RejectReason.LOCKED)
            }
            return AuthResult.Denied(RejectReason.WRONG_CODE)
        }

        failures = 0
        val secret = Secrets.randomHex(32)
        store.put(hello.deviceId, secret)
        newCode()
        return AuthResult.Accepted(secret)
    }

    private fun newCode() {
        pinValue = Secrets.randomPin()
        tokenValue = Secrets.randomHex(16)
        issuedAt = clock()
        onCodeChanged?.invoke()
    }

    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
