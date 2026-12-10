package app.lantaw.core

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** A newer version of an app, ready to download. */
data class Update(val version: String, val url: String, val sha256: String, val size: Long)

/**
 * Looks for new versions in the project's releases on GitHub. This is the only
 * time Lantaw uses the internet, and nothing about the user is sent. With no
 * internet it simply finds nothing.
 */
object Updates {
    private const val REPOSITORY = "engrpanda/lantaw"
    private const val LATEST = "https://api.github.com/repos/$REPOSITORY/releases/latest"
    private const val DOWNLOADS = "https://github.com/$REPOSITORY/releases/download/"

    /** The newer version of [file], or null if this one is current. @throws IOException offline. */
    fun check(current: String, file: String): Update? {
        val connection = open(LATEST)
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (connection.responseCode != 200) throw IOException("GitHub answered ${connection.responseCode}")
            return parse(connection.inputStream.use { it.readBytes() }.decodeToString(), current, file)
        } finally {
            connection.disconnect()
        }
    }

    /** Reads GitHub's description of the latest release. */
    fun parse(json: String, current: String, file: String): Update? {
        try {
            val release = JSONObject(json)
            val version = release.getString("tag_name").removePrefix("v")
            if (!isNewer(version, current)) return null
            val assets = release.getJSONArray("assets")
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.getString("name") == file } ?: return null
            val url = asset.getString("browser_download_url")
            val sha256 = asset.optString("digest").removePrefix("sha256:")
            // Only our own files, and only ones we can check after downloading.
            if (!url.startsWith(DOWNLOADS) || !sha256.matches(Regex("[0-9a-f]{64}"))) return null
            return Update(version, url, sha256, asset.getLong("size"))
        } catch (e: JSONException) {
            return null
        }
    }

    /** Compares versions such as 2.10.0 and 2.9.1. */
    fun isNewer(version: String, than: String): Boolean {
        fun numbers(text: String): List<Int>? {
            val parts = text.split('.').map { it.toIntOrNull() }
            return if (parts.contains(null)) null else parts.filterNotNull()
        }
        val new = numbers(version) ?: return false
        val old = numbers(than) ?: return false
        for (i in 0 until maxOf(new.size, old.size)) {
            val difference = new.getOrElse(i) { 0 } - old.getOrElse(i) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }

    /**
     * Saves the update to [to], reporting progress from 0 to 100.
     * @throws IOException if it fails or the file is not exactly what was published.
     */
    fun download(update: Update, to: File, progress: (Int) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(update.url)
        var complete = false
        try {
            if (connection.responseCode != 200) throw IOException("Download answered ${connection.responseCode}")
            connection.inputStream.use { input ->
                to.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    var shown = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > update.size) throw IOException("The file is too large")
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        val percent = (total * 100 / maxOf(update.size, 1)).toInt()
                        if (percent != shown) {
                            shown = percent
                            progress(percent)
                        }
                    }
                }
            }
            val got = digest.digest().joinToString("") { "%02x".format(it) }
            if (got != update.sha256) throw IOException("The download is damaged")
            complete = true
        } finally {
            connection.disconnect()
            if (!complete) to.delete()
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "Lantaw")
    }
}
