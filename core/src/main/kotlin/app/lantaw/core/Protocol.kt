package app.lantaw.core

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object Protocol {
    const val VERSION = 1
    const val DEFAULT_PORT = 8765

    /** DNS-SD service type the TV advertises. */
    const val SERVICE_TYPE = "_lantaw._tcp."
}

/** How the phone proves it is allowed to cast. */
enum class AuthMethod(val wire: String) {
    /** The 4-digit code shown on the TV. */
    PIN("pin"),

    /** The long one-time token inside the TV's QR code. */
    QR("qr"),

    /** A secret saved from an earlier pairing ("remember my TV"). */
    REMEMBERED("remembered");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value }
    }
}

enum class RejectReason(val wire: String) {
    WRONG_CODE("wrong_code"),
    LOCKED("locked"),
    BUSY("busy"),
    NOT_REMEMBERED("not_remembered"),
    BAD_VERSION("bad_version");

    companion object {
        fun fromWire(value: String) = entries.firstOrNull { it.wire == value } ?: WRONG_CODE
    }
}

/** One signaling message. Sent as JSON text over the WebSocket. */
sealed class Message {
    /** TV → phone, as soon as the socket opens. */
    data class Challenge(val tvId: String, val tvName: String, val nonce: String, val version: Int) : Message()

    /** Phone → TV. */
    data class Hello(val deviceId: String, val deviceName: String, val method: AuthMethod, val proof: String) : Message()

    /** TV → phone. [secret] is set only after a fresh PIN or QR pairing. */
    data class Welcome(val secret: String?) : Message()

    data class Rejected(val reason: RejectReason) : Message()

    data class Offer(val sdp: String) : Message()

    data class Answer(val sdp: String) : Message()

    data class Ice(val sdpMid: String, val sdpMLineIndex: Int, val candidate: String) : Message()

    /** Phone → screen: one classroom tool action, described in Board.kt. */
    data class Board(val json: String) : Message()

    /** Either side ends the session on purpose, so the other must not reconnect. */
    data object Bye : Message()

    fun encode(): String {
        val json = JSONObject()
        when (this) {
            is Challenge -> json.put("type", "challenge").put("tvId", tvId).put("tvName", tvName)
                .put("nonce", nonce).put("version", version)
            is Hello -> json.put("type", "hello").put("deviceId", deviceId).put("deviceName", deviceName)
                .put("method", method.wire).put("proof", proof)
            is Welcome -> json.put("type", "welcome").put("secret", secret ?: "")
            is Rejected -> json.put("type", "rejected").put("reason", reason.wire)
            is Offer -> json.put("type", "offer").put("sdp", sdp)
            is Answer -> json.put("type", "answer").put("sdp", sdp)
            is Ice -> json.put("type", "ice").put("sdpMid", sdpMid).put("sdpMLineIndex", sdpMLineIndex)
                .put("candidate", candidate)
            is Board -> return this.json
            Bye -> json.put("type", "bye")
        }
        return json.toString()
    }

    companion object {
        /** Returns null for anything malformed or unknown. */
        fun decode(text: String): Message? = try {
            val j = JSONObject(text)
            when (j.getString("type")) {
                "challenge" -> Challenge(
                    j.getString("tvId"), j.getString("tvName"), j.getString("nonce"), j.getInt("version"),
                )
                "hello" -> AuthMethod.fromWire(j.getString("method"))?.let {
                    Hello(j.getString("deviceId").take(64), j.getString("deviceName").take(40), it, j.getString("proof"))
                }
                "welcome" -> Welcome(j.optString("secret").ifEmpty { null })
                "rejected" -> Rejected(RejectReason.fromWire(j.getString("reason")))
                "offer" -> Offer(j.getString("sdp"))
                "answer" -> Answer(j.getString("sdp"))
                "ice" -> Ice(j.getString("sdpMid"), j.getInt("sdpMLineIndex"), j.getString("candidate"))
                "board" -> Board(text)
                "bye" -> Bye
                else -> null
            }
        } catch (e: org.json.JSONException) {
            null
        }
    }
}

object Secrets {
    private val random = SecureRandom()

    fun randomHex(bytes: Int): String {
        val buffer = ByteArray(bytes)
        random.nextBytes(buffer)
        return buffer.toHex()
    }

    fun randomPin(): String = random.nextInt(10_000).toString().padStart(4, '0')

    /** Lets a remembered phone prove it knows the secret without sending it again. */
    fun proof(secret: String, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return mac.doFinal(nonce.toByteArray()).toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
