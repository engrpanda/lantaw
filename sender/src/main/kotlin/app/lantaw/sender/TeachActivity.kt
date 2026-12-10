package app.lantaw.sender

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import app.lantaw.board.BoardView
import app.lantaw.core.Tool

/**
 * Classroom tools. While this screen is open the TV shows the whiteboard instead
 * of the phone; the timer stays on the TV after leaving.
 */
class TeachActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val lesson = Classroom.lesson
    private lateinit var board: BoardView
    private lateinit var pageLabel: TextView
    private lateinit var blankButton: Button

    /** Null means the laser pointer. */
    private var tool: Tool? = Tool.PEN
    private var color = COLORS.first()
    private val toolButtons = LinkedHashMap<Button, Tool?>()
    private val colorButtons = LinkedHashMap<View, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        board = BoardView(this).apply {
            state = lesson.state
            blankText = getString(R.string.blank_text)
            setOnTouchListener { _, event -> touch(event) }
        }
        val tools = row().apply {
            addTool(this, R.string.tool_pen, Tool.PEN)
            addTool(this, R.string.tool_highlighter, Tool.HIGHLIGHTER)
            addTool(this, R.string.tool_eraser, Tool.ERASER)
            addTool(this, R.string.tool_laser, null)
            COLORS.forEach { addColor(this, it) }
            addView(button(R.string.undo) { lesson.undo() })
            addView(button(R.string.clear) { lesson.clear() })
        }
        pageLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            minWidth = dp(72)
        }
        blankButton = button(R.string.eyes_on_me) { lesson.setBlank(!lesson.state.blank) }
        val more = row().apply {
            addView(button(R.string.previous_page) { lesson.turn(forward = false) })
            addView(pageLabel)
            addView(button(R.string.next_page) { lesson.turn(forward = true) })
            addView(button(R.string.paper) { lesson.nextPaper() })
            addView(button(R.string.timer) { chooseTimer() })
            addView(blankButton)
            addView(button(R.string.done) { finish() })
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(scrolling(tools))
                addView(board, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(scrolling(more))
            },
        )
        update()
    }

    override fun onStart() {
        super.onStart()
        // A dropped connection leaves the tools open: the screen catches up when it
        // is back. Checked a moment later, once the casting state has been updated.
        Classroom.onChange = { main.post { closeIfStopped() } }
        closeIfStopped()
        lesson.show(true)
        update()
    }

    override fun onStop() {
        Classroom.onChange = null
        lesson.end()
        lesson.laserOff()
        lesson.show(false)
        super.onStop()
    }

    private fun closeIfStopped() {
        val state = CastState.current
        if (state is CastState.Idle || state is CastState.Failed) finish()
    }

    private fun touch(event: MotionEvent): Boolean {
        if (lesson.state.blank) return true
        val (x, y) = board.toBoard(event.x, event.y)
        val current = tool
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                if (current == null) lesson.laser(x, y) else lesson.begin(current, inkFor(current), x, y)
            MotionEvent.ACTION_MOVE ->
                if (current == null) lesson.laser(x, y) else lesson.extend(x, y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                if (current == null) lesson.laserOff() else lesson.end()
        }
        board.refresh()
        return true
    }

    /** A black highlighter would hide the writing, so it is yellow. */
    private fun inkFor(current: Tool) =
        if (current == Tool.HIGHLIGHTER && color == COLORS.first()) "#FFD600" else color

    private fun chooseTimer() {
        val labels = MINUTES.map { resources.getQuantityString(R.plurals.minutes, it, it) } +
            getString(R.string.stopwatch) + getString(R.string.no_timer)
        AlertDialog.Builder(this)
            .setTitle(R.string.timer)
            .setItems(labels.toTypedArray()) { _, index ->
                when {
                    index < MINUTES.size -> lesson.countDown(MINUTES[index] * 60)
                    index == MINUTES.size -> lesson.countUp()
                    else -> lesson.stopTimer()
                }
                update()
            }
            .show()
    }

    /** Redraws the board and shows which choices are active. */
    private fun update() {
        board.refresh()
        pageLabel.text = getString(R.string.page_number, lesson.state.page, lesson.state.pageCount)
        blankButton.setText(if (lesson.state.blank) R.string.show_again else R.string.eyes_on_me)
        for ((button, value) in toolButtons) highlight(button, value == tool)
        for ((view, value) in colorButtons) {
            (view.background as GradientDrawable).setStroke(dp(if (value == color) 4 else 1), Color.WHITE)
        }
    }

    private fun highlight(button: Button, on: Boolean) {
        button.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (on) "#FFB300" else "#33566F"))
        button.setTextColor(if (on) Color.parseColor("#0D2B45") else Color.WHITE)
    }

    private fun button(label: Int, action: () -> Unit) = Button(this).apply {
        setText(label)
        isAllCaps = false
        minWidth = dp(64)
        highlight(this, false)
        setOnClickListener {
            action()
            update()
        }
    }

    private fun addTool(row: LinearLayout, label: Int, value: Tool?) {
        val button = button(label) { tool = value }
        toolButtons[button] = value
        row.addView(button)
    }

    private fun addColor(row: LinearLayout, value: String) {
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(value))
            }
            contentDescription = getString(R.string.ink_color, COLORS.indexOf(value) + 1)
            setOnClickListener {
                color = value
                if (tool == null || tool == Tool.ERASER) tool = Tool.PEN
                update()
            }
        }
        colorButtons[dot] = value
        row.addView(dot, LinearLayout.LayoutParams(dp(36), dp(36)).apply { setMargins(dp(6), 0, dp(6), 0) })
    }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun scrolling(content: View) = HorizontalScrollView(this).apply {
        isFillViewport = true
        addView(content, WRAP_CONTENT, WRAP_CONTENT)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        val COLORS = listOf("#111111", "#1565C0", "#D32F2F", "#2E7D32")
        val MINUTES = listOf(1, 3, 5, 10, 15)
    }
}
