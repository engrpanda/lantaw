package app.lantaw.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardTest {
    private var now = 1_000_000L
    private val lesson = Lesson { now }
    private val screen = BoardState { now }

    init {
        lesson.send = { screen.apply(it) }
    }

    private fun scribble(points: Int = 3) {
        lesson.begin(Tool.PEN, "#111111", 0.1f, 0.1f)
        for (i in 1 until points) lesson.extend(0.1f + i * 0.0001f, 0.2f)
        lesson.end()
    }

    @Test
    fun `the screen follows drawing, undo and clear`() {
        lesson.show(true)
        scribble()
        scribble()
        assertTrue(screen.shown)
        assertEquals(2, screen.strokes.size)
        assertEquals(6, screen.strokes[0].points.size)

        lesson.undo()
        assertEquals(1, screen.strokes.size)
        lesson.clear()
        assertEquals(0, screen.strokes.size)
    }

    @Test
    fun `pages keep their own drawings`() {
        lesson.turn(forward = true) // the first page is empty, so there is nothing to add
        assertEquals(1, screen.pageCount)
        scribble()
        lesson.nextPaper()
        lesson.turn(forward = true)
        assertEquals(2, screen.page)
        assertEquals(0, screen.strokes.size)
        assertEquals(Paper.GRID, screen.paper)

        lesson.turn(forward = false)
        assertEquals(1, screen.page)
        assertEquals(1, screen.strokes.size)
    }

    @Test
    fun `a screen that connects late catches up, in small messages`() {
        lesson.send = null
        lesson.show(true)
        scribble(points = 2_000)
        lesson.countDown(60)
        now += 15_000

        val late = BoardState { now }
        val messages = lesson.snapshot()
        messages.forEach { late.apply(it) }

        assertTrue(messages.all { it.length < 64 * 1024 })
        assertTrue(late.shown)
        assertEquals(1, late.strokes.size)
        assertEquals(4_000, late.strokes[0].points.size)
        assertEquals(45, late.timerValue())
    }

    @Test
    fun `timers count down to zero, or up`() {
        lesson.countDown(10)
        now += 4_000
        assertEquals(6, screen.timerValue())
        now += 60_000
        assertEquals(0, screen.timerValue())

        lesson.countUp()
        now += 75_000
        assertEquals(75, screen.timerValue())
        lesson.stopTimer()
        assertNull(screen.timerMode)
    }

    @Test
    fun `drawing on the camera leaves the whiteboard alone`() {
        scribble()
        lesson.nextPaper()
        lesson.overCamera(true)
        assertEquals(Paper.NONE, screen.paper)
        assertEquals(0, screen.strokes.size)
        scribble()
        lesson.nextPaper() // there is no paper to change here
        lesson.turn(forward = true)
        assertEquals(Paper.NONE, screen.paper)
        assertEquals(1, screen.strokes.size)

        lesson.overCamera(false)
        assertEquals(Paper.GRID, screen.paper)
        assertEquals(1, screen.strokes.size)
        // Choosing paper never lands on "no paper".
        repeat(8) {
            lesson.nextPaper()
            assertTrue(screen.paper != Paper.NONE)
        }
    }

    @Test
    fun `slides arrive whole and keep their own marks`() {
        val picture = "abcdefgh".repeat(30_000)
        val sizes = ArrayList<Int>()
        lesson.send = {
            sizes.add(it.length)
            screen.apply(it)
        }
        scribble() // on the whiteboard
        lesson.showSlide(1, 3, picture)
        assertEquals(Paper.SLIDE, screen.paper)
        assertEquals(picture, screen.image)
        assertEquals(0, screen.strokes.size)
        assertTrue(sizes.all { it < 64 * 1024 })

        scribble()
        lesson.showSlide(2, 3, "second")
        assertEquals("second", screen.image)
        assertEquals(0, screen.strokes.size)
        lesson.showSlide(1, 3, picture)
        assertEquals(1, screen.strokes.size)

        // A screen that reconnects gets the slide again.
        val late = BoardState { now }
        lesson.snapshot().forEach { late.apply(it) }
        assertEquals(picture, late.image)
        assertEquals(1, late.strokes.size)

        lesson.leaveSlides(forget = true)
        assertNull(screen.image)
        assertEquals(1, screen.strokes.size) // the whiteboard, untouched
    }

    @Test
    fun `spotlight and shade turn on and off, and survive reconnecting`() {
        lesson.spotlight(0.25f, 0.75f)
        lesson.shade(0.4f)
        val late = BoardState { now }
        lesson.snapshot().forEach { late.apply(it) }
        assertEquals(0.25f, late.spot!!.first, 0.001f)
        assertEquals(0.4f, late.reveal!!, 0.001f)

        lesson.spotlightOff()
        lesson.shadeOff()
        assertNull(screen.spot)
        assertNull(screen.reveal)
    }

    @Test
    fun `nonsense is ignored`() {
        screen.apply("not json")
        screen.apply("""{"type":"board","op":"draw"}""")
        screen.apply("""{"type":"board","op":"explode"}""")
        assertEquals(0, screen.strokes.size)
    }

    @Test
    fun `board messages travel through the protocol unchanged`() {
        val text = """{"type":"board","op":"blank","on":true}"""
        val decoded = Message.decode(text) as Message.Board
        screen.apply(decoded.encode())
        assertTrue(screen.blank)
    }
}
