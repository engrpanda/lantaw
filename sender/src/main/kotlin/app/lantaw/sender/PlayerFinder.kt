package app.lantaw.sender

import android.os.Handler
import android.os.Looper
import app.lantaw.core.Dlna
import app.lantaw.core.DlnaTv
import app.lantaw.core.localIpAddress
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Looks for TVs that can play the screen with their built-in player, every few
 * seconds while started. Main thread only; [onChange] is called there.
 */
class PlayerFinder(private val onChange: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private var searching = false
    private var misses = 0

    var tvs: List<DlnaTv> = emptyList()
        private set

    private val search = Runnable { search() }

    fun start() {
        if (running) return
        running = true
        search()
    }

    fun stop() {
        running = false
        main.removeCallbacks(search)
    }

    private fun search() {
        if (searching) return
        searching = true
        thread(name = "LantawTvSearch") {
            val found = try {
                Dlna.search(localAddress = localIpAddress())
            } catch (e: IOException) {
                emptyList()
            }
            main.post { finished(found) }
        }
    }

    private fun finished(found: List<DlnaTv>) {
        searching = false
        if (!running) return
        // Wi-Fi often loses a reply, so do not remove a TV after one quiet search.
        misses = if (found.isEmpty()) misses + 1 else 0
        val next = if (found.isEmpty() && misses < 3) tvs else found.sortedBy { it.name }
        if (next != tvs) {
            tvs = next
            onChange()
        }
        main.postDelayed(search, INTERVAL_MS)
    }

    private companion object {
        const val INTERVAL_MS = 10_000L
    }
}
