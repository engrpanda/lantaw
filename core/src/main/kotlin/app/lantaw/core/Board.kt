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
 *
 * Positions run from 0 to 1 across a 16:9 board.
 * The browser version of the drawing rules is sender/src/main/assets/web/board.js.
 */

/** [NONE] means no paper: only the ink, over the video. Used on the document camera. */
enum class Paper(val wire: String) { BLANK("blank"), GRID("grid"), LINES("lines"), GRAPH("graph"), NONE("none") }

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
                }
                "draw" -> draw(j)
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
    }
}

/**
 * The teacher's side: keeps every page, and turns each action into the messages
 * the screen needs. [state] mirrors what the screen shows, for the phone to draw.
 */
class Lesson(private val clock: () -> Long = System::currentTimeMillis) {
    private class Page(var paper: Paper = Paper.BLANK) {
        val strokes = ArrayList<Stroke>()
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

    private val current get() = if (onCamera) cameraPage else pages[index]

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
        if (onCamera) return
        val papers = Paper.entries - Paper.NONE
        current.paper = papers[(papers.indexOf(current.paper) + 1) % papers.size]
        redraw()
    }

    /** Moves to the page before or after; going past the last one adds a page. */
    fun turn(forward: Boolean) {
        end()
        if (onCamera) return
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
        val messages = arrayListOf(pageMessage())
        for (stroke in current.strokes) {
            for (piece in stroke.points.chunked(POINTS_PER_MESSAGE * 2)) {
                messages.add(drawMessage(stroke, piece).toString())
            }
        }
        return messages
    }

    private fun pageMessage() = message("page").put("paper", current.paper.wire)
        .put("n", if (onCamera) 1 else index + 1).put("of", if (onCamera) 1 else pages.size).toString()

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
    }
}
