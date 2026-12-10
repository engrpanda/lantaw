package app.lantaw.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

data class TvAddress(val host: String, val port: Int = Protocol.DEFAULT_PORT) {
    override fun toString() = if (port == Protocol.DEFAULT_PORT) host else "$host:$port"

    companion object {
        private val HOST = Regex("[A-Za-z0-9.-]+")

        /** Accepts "192.168.1.42" or "192.168.1.42:8765". */
        fun parse(text: String): TvAddress? {
            val trimmed = text.trim().removePrefix("ws://").removePrefix("http://").trimEnd('/')
            val host = trimmed.substringBefore(':')
            if (!HOST.matches(host) || !host.contains('.')) return null
            if (!trimmed.contains(':')) return TvAddress(host)
            val port = trimmed.substringAfter(':').toIntOrNull() ?: return null
            return if (port in 1..65535) TvAddress(host, port) else null
        }
    }
}

/** The contents of the QR code on the TV: connection details only, never video. */
data class PairingLink(val address: TvAddress, val token: String, val tvId: String, val tvName: String) {
    fun encode(): String =
        "lantaw://pair?h=${enc(address.host)}&p=${address.port}&t=${enc(token)}&id=${enc(tvId)}&n=${enc(tvName)}"

    companion object {
        fun parse(text: String): PairingLink? {
            return try {
                val uri = URI(text.trim())
                if (uri.scheme != "lantaw" || uri.host != "pair") return null
                val q = uri.rawQuery.split('&').associate {
                    it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8")
                }
                val address = TvAddress.parse("${q["h"]}:${q["p"]}") ?: return null
                PairingLink(address, q["t"] ?: return null, q["id"] ?: return null, q["n"] ?: "TV")
            } catch (e: Exception) {
                null
            }
        }

        private fun enc(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
