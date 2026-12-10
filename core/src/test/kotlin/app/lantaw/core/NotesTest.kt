package app.lantaw.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class NotesTest {
    private val pdf = ByteArray(300_000) { (it % 251).toByte() }

    private fun get(server: NotesServer, path: String): Pair<Int, ByteArray> {
        val connection = URL("http://127.0.0.1:${server.port}$path").openConnection() as HttpURLConnection
        val code = connection.responseCode
        val body = if (code == 200) connection.inputStream.use { it.readBytes() } else ByteArray(0)
        return code to body
    }

    @Test
    fun `a whole class can download the notes, but only with the link`() {
        val server = NotesServer(pdf, requestedPort = 0)
        server.start()
        try {
            val (code, page) = get(server, server.path)
            assertEquals(200, code)
            assertTrue(String(page).contains("${server.path}/${NotesServer.FILE_NAME}"))

            val students = Executors.newFixedThreadPool(30)
            val downloads = students.invokeAll(
                List(30) { Callable { get(server, "${server.path}/${NotesServer.FILE_NAME}") } },
            )
            downloads.forEach { assertArrayEquals(pdf, it.get().second) }
            students.shutdown()

            assertEquals(404, get(server, "/").first)
            assertEquals(404, get(server, "/${NotesServer.FILE_NAME}").first)
            assertEquals(404, get(server, "/00000000/${NotesServer.FILE_NAME}").first)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `notes are the drawn whiteboard pages and the marked file pages`() {
        val lesson = Lesson()
        fun scribble() {
            lesson.begin(Tool.PEN, "#111111", 0.1f, 0.1f)
            lesson.extend(0.5f, 0.5f)
            lesson.end()
        }
        assertEquals(0, lesson.notes().size)

        scribble()
        lesson.turn(forward = true) // a second, empty page: not worth keeping
        lesson.showSlide(1, 3, "one")
        lesson.showSlide(2, 3, "two")
        scribble()
        lesson.showSlide(3, 3, "three")
        assertEquals(2, lesson.notes().size) // while still presenting

        lesson.leaveSlides(forget = true)
        val notes = lesson.notes()
        assertEquals(2, notes.size)
        assertEquals(Paper.BLANK, notes[0].paper)
        assertEquals(Paper.SLIDE, notes[1].paper)
        assertEquals("two", notes[1].image)
        assertEquals(1, notes[1].strokes.size)
        assertTrue(notes.all { it.shown })

        // Another file keeps the first one's marks.
        lesson.showSlide(2, 2, "other")
        scribble()
        lesson.leaveSlides(forget = true)
        assertEquals(3, lesson.notes().size)
    }
}
