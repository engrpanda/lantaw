package app.lantaw.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private val hash = "a".repeat(64)

    private fun release(
        tag: String = "v2.2.0",
        url: String = "https://github.com/engrpanda/lantaw/releases/download/v2.2.0/Lantaw-Phone.apk",
        digest: String = "sha256:$hash",
    ) = """{"tag_name":"$tag","assets":[
        {"name":"Lantaw-TV.apk","size":5,"digest":"sha256:$hash","browser_download_url":"x"},
        {"name":"Lantaw-Phone.apk","size":1234,"digest":"$digest","browser_download_url":"$url"}]}"""

    @Test
    fun `versions compare as numbers`() {
        assertTrue(Updates.isNewer("2.2.0", "2.1.0"))
        assertTrue(Updates.isNewer("2.10.0", "2.9.9"))
        assertTrue(Updates.isNewer("3.0", "2.9.9"))
        assertFalse(Updates.isNewer("2.1.0", "2.1.0"))
        assertFalse(Updates.isNewer("2.1", "2.1.0"))
        assertFalse(Updates.isNewer("2.0.0", "2.1.0"))
        assertFalse(Updates.isNewer("nightly", "2.1.0"))
    }

    @Test
    fun `finds this app's file in a newer release`() {
        val update = Updates.parse(release(), "2.1.0", "Lantaw-Phone.apk")!!
        assertEquals("2.2.0", update.version)
        assertEquals(1234L, update.size)
        assertEquals(hash, update.sha256)
    }

    @Test
    fun `ignores old releases and anything it cannot trust`() {
        fun find(json: String) = Updates.parse(json, "2.1.0", "Lantaw-Phone.apk")
        assertNull(find(release(tag = "v2.1.0")))
        assertNull(find(release(url = "https://example.com/Lantaw-Phone.apk")))
        assertNull(find(release(digest = "")))
        assertNull(find("""{"tag_name":"v9.0.0","assets":[]}"""))
        assertNull(find("<html>Wi-Fi sign-in page</html>"))
    }
}
