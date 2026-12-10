package app.lantaw.sender

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.lantaw.core.Protocol
import app.lantaw.core.TvAddress

data class FoundTv(val id: String, val name: String, val address: TvAddress)

/** Looks for Lantaw TVs on the local network. [onChange] runs on the main thread. */
class TvFinder(context: Context, private val onChange: (List<FoundTv>) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val main = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, FoundTv>() // keyed by service name
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    val tvs: List<FoundTv> get() = found.values.distinctBy { it.id }

    fun start() {
        if (listener != null) return
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    toResolve.add(info)
                    resolveNext()
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                main.post { if (found.remove(info.serviceName) != null) onChange(tvs) }
            }

            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                Log.w(TAG, "Discovery failed to start: $error")
            }

            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        listener = discovery
    }

    fun stop() {
        val current = listener ?: return
        listener = null
        toResolve.clear()
        try {
            nsd.stopServiceDiscovery(current)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Discovery was not running", e)
        }
    }

    /** Android can only resolve one service at a time. */
    @Suppress("DEPRECATION") // The replacement needs Android 14.
    private fun resolveNext() {
        if (resolving) return
        val next = toResolve.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) {
                main.post {
                    val host = info.host?.hostAddress
                    val id = info.attributes["id"]?.let { String(it) }
                    if (host != null && id != null && !host.contains(':')) {
                        found[info.serviceName] = FoundTv(id, info.serviceName, TvAddress(host, info.port))
                        onChange(tvs)
                    }
                    resolving = false
                    resolveNext()
                }
            }

            override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                main.post {
                    resolving = false
                    resolveNext()
                }
            }
        })
    }

    private companion object {
        const val TAG = "Lantaw"
    }
}
