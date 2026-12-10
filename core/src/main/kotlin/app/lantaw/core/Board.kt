package app.lantaw.core

import org.json.JSONArray
import org.json.JSONObject

/*
 * Classroom tools. The phone does not stream the whiteboard as video: it sends
 * small messages, and the receiving screen draws them sharply itself.
 *
 *   {"type":"board","op":"show","on":true}                 whiteboard visible
 *   {"type":"board","op":"page","paper":"grid","n":1,"of":2}   start an empty page
 *                                       (paper "none": ink only, over the video)
 *   {"type":"board","op":"draw","id":7,"tool":"pen","color":"#111111","points":[x,y,...]}
 *   {"type":"board","op":"laser","on":true,"x":0.5,"y":0.5}
 *   {"type":"board","op":"timer","mode":"down","seconds":300}  or "up", or "off"
 *   {"type":"board","op":"blank","on":true}                "Eyes on me"
 *   {"type":"board","op":"image","part":0,"parts":3,"data":"..."}   the picture on a
 *                                       "slide" page: a JPEG as base64, in pieces
 *   {"type":"board","op":"spot","on":true,"x":0.5,"y":0.5}    spotlight
 *   {"type":"board","op":"shade","on":true,"reveal":0.3}      hide below this height
 *
 * Positions run from 0 to 1 across a 16:9 board.
 * The browser version of the drawing rules is sender/src/main/assets/web/board.js.
 */

/**
 * [NONE] means no paper: only the ink, over the video (document camera).
 * [SLIDE] is a page of a file the teacher is presenting.
 */
enum class Paper(val wire: String) {
    BLANK("blank"), GRID("grid"), LINES("lines"), GRAPH("graph"), NONE("none"), SLIDE("slide");

    companion object {
        /** The ones a teacher can pick for the whiteboard. */
        val CHOICES = listOf(BLANK, GRID, LINES, GRAPH)
    }
}

enum class Tool(val wire: String) { PEN("pen"), HIGHLIGHTER("mark"), ERASER("erase") }

class Stroke(val id: Int, val tool: Tool, val color: String) {
    /** x, y, x, y, ... */
    val points = ArrayList<Float>()
}

/** What a screen is currently showing: only the current page. */
class BoardState(private val clock: () -> Long = System::currentTimeMillis) {
    var shown = false
        private set
    var blank = false
        private set
    var paper = Paper.BLANK
        private set
    var page = 1
        private set
    var pageCount = 1
        private set
    val strokes = ArrayList<Stroke>()

    /** The laser dot as x, y, or null when it is off. */
    var laser: Pair<Float, Float>? = null
        private set

    /** The current slide as a base64 JPEG, once all its pieces have arrived. */
    var image: String? = null
        private set
    private val incoming = StringBuilder()

    /** Centre of the spotlight as x, y, or null when it is off. */
    var spot: Pair<Float, Float>? = null
        private set

    /** How far down the page is uncovered, 0 to 1, or null when there is no shade. */
    var reveal: Float? = null
        private set

    /** "down", "up" or null. */
    var timerMode: String? = null
        private set
    private var timerSeconds = 0
    private var timerSetAt = 0L
    private var pointCount = 0

    /** Seconds to display: time left when counting down, time passed when counting up. */
    fun timerValue(): Int {
        val passed = ((clock() - timerSetAt) / 1000).toInt()
        return if (timerMode == "down") maxOf(0, timerSeconds - passed) else timerSeconds + passed
    }

    fun reset() {
        shown = false
        blank = false
        paper = Paper.BLANK
        page = 1
        pageCount = 1
        strokes.clear()
        pointCount = 0
        laser = null
        timerMode = null
        image = null
        incoming.setLength(0)
        spot = null
        reveal = null
    }

    /** Anything unknown or malformed is ignored. */
    fun apply(message: String) {
        try {
            val j = JSONObject(message)
            when (j.getString("op")) {
                "show" -> shown = j.getBoolean("on")
                "blank" -> blank = j.getBoolean("on")
                "page" -> {
                    paper = Paper.entries.firstOrNull { it.wire == j.getString("paper") } ?: Paper.BLANK
                    page = j.getInt("n")
                    pageCount = j.getInt("of")
                    strokes.clear()
                    pointCount = 0
                    image = null
                    incoming.setLength(0)
                }
                "draw" -> draw(j)
                "image" -> {
                    if (j.getInt("part") == 0) incoming.setLength(0)
                    val data = j.getString("data")
                    if (incoming.length + data.length <= MAX_IMAGE_CHARS) incoming.append(data)
                    if (j.getInt("part") == j.getInt("parts") - 1) {
                        image = incoming.toString()
                        incoming.setLength(0)
                    }
                }
                "spot" -> spot =
                    if (j.getBoolean("on")) j.getDouble("x").toFloat() to j.getDouble("y").toFloat() else null
                "shade" -> reveal = if (j.getBoolean("on")) j.getDouble("reveal").toFloat() else null
                "laser" -> laser =
                    if (j.getBoolean("on")) j.getDouble("x").toFloat() to j.getDouble("y").toFloat() else null
                "timer" -> {
                    val mode = j.getString("mode")
                    timerMode = mode.takeIf { it == "down" || it == "up" }
                    timerSeconds = j.optInt("seconds")
                    timerSetAt = clock()
                }
            }
        } catch (e: org.json.JSONException) {
            // Not something we understand.
        }
    }

    private fun draw(j: JSONObject) {
        val tool = Tool.entries.firstOrNull { it.wire == j.getString("tool") } ?: return
        val id = j.getInt("id")
        val points = j.getJSONArray("points")
        if (pointCount + points.length() / 2 > MAX_POINTS) return
        val stroke = strokes.lastOrNull()?.takeIf { it.id == id }
            ?: Stroke(id, tool, j.getString("color")).also { strokes.add(it) }
        for (i in 0 until points.length() - 1 step 2) {
            stroke.points.add(points.getDouble(i).toFloat())
            stroke.points.add(points.getDouble(i + 1).toFloat())
            pointCount++
        }
    }

    private companion object {
        const val MAX_POINTS = 100_000
        const val MAX_IMAGE_CHARS = 4_000_000
    }
}

/**
 * The teacher's side: keeps every page, and turns each action into the messages
 * the screen needs. [state] mirrors what the screen shows, for the phone to draw.
 */
class Lesson(private val clock: () -> Long = System::currentTimeMillis) {
    private class Page(var paper: Paper = Paper.BLANK) {
        val strokes = ArrayList<Stroke>()
        /** For a page of a presented file: its picture. */
        var image = ""
    }

    private val pages = arrayListOf(Page())
    private var index = 0
    private var nextId = 1
    private var drawing: Stroke? = null

    val state = BoardState(clock)

    /** Where messages go; null while no screen is connected. */
    var send: ((String) -> Unit)? = null

    /** The drawing over the document camera, separate from the whiteboard pages. */
    private val cameraPage = Page(Paper.NONE)
    private var onCamera = false

    /** The file being presented: the marks on each page, and the page on screen. */
    private val slideMarks = HashMap<Int, Page>()
    private var slide = 0
    private var slideCount = 0
    private var slideImage = ""
    /** Marked pages of files presented earlier, kept for the notes. */
    private val keptSlides = ArrayList<Page>()
    private val presenting get() = slideCount > 0

    private val current
        get() = when {
            onCamera -> cameraPage
            presenting -> slideMarks.getOrPut(slide) { Page(Paper.SLIDE) }
            else -> pages[index]
        }

    init {
        state.apply(pageMessage())
    }

    fun show(on: Boolean) = emit(message("show").put("on", on))

    fun setBlank(on: Boolean) = emit(message("blank").put("on", on))

    fun begin(tool: Tool, color: String, x: Float, y: Float) {
        val stroke = Stroke(nextId++, tool, color)
        stroke.points.add(x)
        stroke.points.add(y)
        current.strokes.add(stroke)
        drawing = stroke
        emit(drawMessage(stroke, listOf(x, y)))
    }

    fun extend(x: Float, y: Float) {
        val stroke = drawing ?: return
        stroke.points.add(x)
        stroke.points.add(y)
        emit(drawMessage(stroke, listOf(x, y)))
    }

    fun end() {
        drawing = null
    }

    fun undo() {
        end()
        if (current.strokes.isEmpty()) return
        current.strokes.removeAt(current.strokes.lastIndex)
        redraw()
    }

    fun clear() {
        end()
        current.strokes.clear()
        redraw()
    }

    /** Switches drawing between the whiteboard and the camera picture. */
    fun overCamera(on: Boolean) {
        end()
        if (on == onCamera) return
        onCamera = on
        // Old marks would not line up with what the camera sees now.
        cameraPage.strokes.clear()
        redraw()
    }

    fun nextPaper() {
        if (onCamera || presenting) return
        current.paper = Paper.CHOICES[(Paper.CHOICES.indexOf(current.paper) + 1) % Paper.CHOICES.size]
        redraw()
    }

    /** Puts page [number] (from 1) of a file on the screen. [jpeg] is base64. */
    fun showSlide(number: Int, count: Int, jpeg: String) {
        end()
        slide = number
        slideCount = count
        slideImage = jpeg
        current.image = jpeg
        redraw()
    }

    /**
     * Back to the whiteboard. With [forget], the file is finished with: its marked
     * pages are only kept for the notes.
     */
    fun leaveSlides(forget: Boolean) {
        end()
        if (forget) {
            keptSlides.addAll(markedSlides())
            slideMarks.clear()
        }
        if (!presenting) return
        slideCount = 0
        slideImage = ""
        redraw()
    }

    /**
     * Everything worth taking home: the whiteboard pages that have drawing on
     * them, then the pages of files the teacher marked. Each is ready to draw.
     */
    fun notes(): List<BoardState> = (pages.filter { it.strokes.isNotEmpty() } + keptSlides + markedSlides()).map { page ->
        BoardState(clock).also { state ->
            state.apply(message("page").put("paper", page.paper.wire).put("n", 1).put("of", 1).toString())
            messagesFor(page, page.image).forEach { state.apply(it) }
            state.apply(message("show").put("on", true).toString())
        }
    }

    private fun markedSlides() = slideMarks.toSortedMap().values.filter { it.strokes.isNotEmpty() }

    fun spotlight(x: Float, y: Float) = emit(message("spot").put("on", true).put("x", round(x)).put("y", round(y)))

    fun spotlightOff() = emit(message("spot").put("on", false))

    fun shade(reveal: Float) = emit(message("shade").put("on", true).put("reveal", round(reveal)))

    fun shadeOff() = emit(message("shade").put("on", false))

    /** Moves to the page before or after; going past the last one adds a page. */
    fun turn(forward: Boolean) {
        end()
        if (onCamera || presenting) return
        if (forward) {
            if (index == pages.lastIndex) {
                // An empty last page is already a new page.
                if (current.strokes.isEmpty()) return
                pages.add(Page(current.paper))
            }
            index++
        } else {
            if (index == 0) return
            index--
        }
        redraw()
    }

    fun laser(x: Float, y: Float) = emit(message("laser").put("on", true).put("x", round(x)).put("y", round(y)))

    fun laserOff() = emit(message("laser").put("on", false))

    fun countDown(seconds: Int) = emit(message("timer").put("mode", "down").put("seconds", seconds))

    fun countUp() = emit(message("timer").put("mode", "up").put("seconds", 0))

    fun stopTimer() = emit(message("timer").put("mode", "off"))

    /** Everything a screen that has just connected needs to catch up. */
    fun snapshot(): List<String> {
        val messages = ArrayList<String>()
        messages.addAll(pageMessages())
        state.timerMode?.let {
            messages.add(message("timer").put("mode", it).put("seconds", state.timerValue()).toString())
        }
        state.spot?.let { (x, y) ->
            messages.add(message("spot").put("on", true).put("x", round(x)).put("y", round(y)).toString())
        }
        state.reveal?.let { messages.add(message("shade").put("on", true).put("reveal", round(it)).toString()) }
        messages.add(message("blank").put("on", state.blank).toString())
        messages.add(message("show").put("on", state.shown).toString())
        return messages
    }

    private fun redraw() {
        for (text in pageMessages()) {
            state.apply(text)
            send?.invoke(text)
        }
    }

    /** The current page, in pieces small enough for any receiver. */
    private fun pageMessages(): List<String> {
        return listOf(pageMessage()) + messagesFor(current, slideImage)
    }

    /** The picture and the drawing on a page. */
    private fun messagesFor(page: Page, image: String): List<String> {
        val messages = ArrayList<String>()
        if (page.paper == Paper.SLIDE) {
            val pieces = image.chunked(IMAGE_CHARS_PER_MESSAGE)
            pieces.forEachIndexed { part, data ->
                messages.add(message("image").put("part", part).put("parts", pieces.size).put("data", data).toString())
            }
        }
        for (stroke in page.strokes) {
            for (piece in stroke.points.chunked(POINTS_PER_MESSAGE * 2)) {
                messages.add(drawMessage(stroke, piece).toString())
            }
        }
        return messages
    }

    private fun pageMessage(): String {
        val (number, count) = when {
            onCamera -> 1 to 1
            presenting -> slide to slideCount
            else -> index + 1 to pages.size
        }
        return message("page").put("paper", current.paper.wire).put("n", number).put("of", count).toString()
    }

    private fun drawMessage(stroke: Stroke, points: List<Float>): JSONObject {
        val array = JSONArray()
        points.forEach { array.put(round(it)) }
        return message("draw").put("id", stroke.id).put("tool", stroke.tool.wire).put("color", stroke.color)
            .put("points", array)
    }

    private fun message(op: String) = JSONObject().put("type", "board").put("op", op)

    private fun emit(message: JSONObject) {
        val text = message.toString()
        state.apply(text)
        send?.invoke(text)
    }

    private fun round(value: Float) = Math.round(value.coerceIn(0f, 1f) * 10_000) / 10_000.0

    private companion object {
        const val POINTS_PER_MESSAGE = 400
        const val IMAGE_CHARS_PER_MESSAGE = 48_000
    }
}
