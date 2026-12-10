package app.lantaw.sender

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.lantaw.board.BoardView
import app.lantaw.core.Tool
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Presenting a PDF or pictures. The TV shows the current page; the phone also
 * shows the next one and works as the clicker. The volume buttons turn pages too.
 */
class PresentActivity : Activity() {
    private enum class Mode { PEN, POINTER, SPOTLIGHT, SHADE }

    private val main = Handler(Looper.getMainLooper())
    /** Reading and drawing pages is slow, and must happen one at a time. */
    private val worker = Executors.newSingleThreadExecutor()
    private val lesson = Classroom.lesson

    private var slides: Slides? = null
    private var count = 0
    private var number = 1
    /** The picture of the page on screen, once it has been drawn. */
    private var picture: String? = null
    private var mode = Mode.PEN
    private var visible = false

    private lateinit var board: BoardView
    private lateinit var pageLabel: TextView
    private lateinit var upNext: TextView
    private lateinit var nextPicture: ImageView
    private lateinit var blankButton: Button
    private val modeButtons = LinkedHashMap<Mode, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildScreen()

        val clip = intent.clipData
        val files = if (clip == null) emptyList() else (0 until clip.itemCount).map { clip.getItemAt(it).uri }
        if (files.isEmpty()) {
            finish()
            return
        }
        open(files)
    }

    private fun open(files: List<Uri>) {
        pageLabel.setText(R.string.opening)
        worker.execute {
            val opened = try {
                Slides.open(applicationContext, files).takeIf { it.count > 0 }
            } catch (e: Exception) {
                Log.w(TAG, "Could not open the file", e)
                null
            }
            main.post {
                if (isDestroyed) {
                    opened?.close()
                } else if (opened == null) {
                    fail()
                } else {
                    slides = opened
                    count = opened.count
                    go(1)
                }
            }
        }
    }

    /** Shows page [target], drawing it first. */
    private fun go(target: Int) {
        val source = slides ?: return
        if (target < 1 || target > count) return
        number = target
        worker.execute {
            // The teacher has already moved on.
            if (target != number || isDestroyed) return@execute
            try {
                val page = source.render(target - 1, WIDTH, HEIGHT)
                val jpeg = encode(page)
                page.recycle()
                val next = if (target < count) source.render(target, WIDTH / 4, HEIGHT / 4) else null
                main.post { if (target == number && !isDestroyed) show(jpeg, next) }
            } catch (e: Exception) {
                Log.w(TAG, "Could not draw page $target", e)
                main.post { fail() }
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Page $target is too large", e)
                main.post { fail() }
            }
        }
    }

    private fun show(jpeg: String, next: Bitmap?) {
        picture = jpeg
        nextPicture.setImageBitmap(next)
        nextPicture.visibility = if (next == null) View.INVISIBLE else View.VISIBLE
        upNext.setText(if (next == null) R.string.last_page else R.string.up_next)
        if (visible) {
            lesson.showSlide(number, count, jpeg)
            lesson.show(true)
            // A new page starts covered again.
            if (mode == Mode.SHADE) lesson.shade(FIRST_REVEAL)
        }
        update()
    }

    private fun fail() {
        Toast.makeText(this, R.string.file_failed, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun encode(page: Bitmap): String {
        val bytes = ByteArrayOutputStream()
        page.compress(Bitmap.CompressFormat.JPEG, QUALITY, bytes)
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        Classroom.onChange = { main.post { closeIfStopped() } }
        closeIfStopped()
        // Coming back from another app.
        picture?.let {
            lesson.showSlide(number, count, it)
            lesson.show(true)
            choose(mode)
        }
    }

    override fun onStop() {
        visible = false
        Classroom.onChange = null
        lesson.end()
        lesson.laserOff()
        lesson.spotlightOff()
        lesson.shadeOff()
        lesson.show(false)
        lesson.leaveSlides(forget = isFinishing)
        super.onStop()
    }

    override fun onDestroy() {
        worker.execute { slides?.close() }
        worker.shutdown()
        super.onDestroy()
    }

    private fun closeIfStopped() {
        val state = CastState.current
        if (state is CastState.Idle || state is CastState.Failed) finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_DOWN -> {
            go(number + 1)
            true
        }
        KeyEvent.KEYCODE_VOLUME_UP -> {
            go(number - 1)
            true
        }
        else -> super.onKeyDown(keyCode, event)
    }

    private fun touch(event: MotionEvent): Boolean {
        if (lesson.state.blank || picture == null) return true
        val (x, y) = board.toBoard(event.x, event.y)
        val down = event.actionMasked == MotionEvent.ACTION_DOWN
        val up = event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL
        when (mode) {
            Mode.PEN -> when {
                down -> lesson.begin(Tool.PEN, INK, x, y)
                up -> lesson.end()
                else -> lesson.extend(x, y)
            }
            Mode.POINTER -> if (up) lesson.laserOff() else lesson.laser(x, y)
            // These stay where the finger leaves them.
            Mode.SPOTLIGHT -> if (!up) lesson.spotlight(x, y)
            Mode.SHADE -> if (!up) lesson.shade(y)
        }
        board.refresh()
        return true
    }

    private fun choose(next: Mode) {
        mode = next
        if (next == Mode.SPOTLIGHT) lesson.spotlight(0.5f, 0.5f) else lesson.spotlightOff()
        if (next == Mode.SHADE) lesson.shade(FIRST_REVEAL) else lesson.shadeOff()
        update()
    }

    private fun update() {
        board.refresh()
        if (picture != null) pageLabel.text = getString(R.string.page_number, number, count)
        blankButton.setText(if (lesson.state.blank) R.string.show_again else R.string.eyes_on_me)
        for ((value, button) in modeButtons) highlight(button, value == mode)
    }

    private fun buildScreen() {
        board = BoardView(this).apply {
            state = lesson.state
            blankText = getString(R.string.blank_text)
            setOnTouchListener { _, event -> touch(event) }
        }
        pageLabel = label(20f)
        upNext = label(14f)
        nextPicture = ImageView(this).apply {
            adjustViewBounds = true
            contentDescription = getString(R.string.up_next)
            setOnClickListener { go(number + 1) }
        }
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
            addView(pageLabel)
            addView(upNext)
            addView(nextPicture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(button(R.string.next_slide) { go(number + 1) }.apply { minHeight = dp(72) }, MATCH_PARENT, WRAP_CONTENT)
            addView(button(R.string.previous_page) { go(number - 1) }, MATCH_PARENT, WRAP_CONTENT)
        }
        val top = LinearLayout(this).apply {
            addView(board, LinearLayout.LayoutParams(0, MATCH_PARENT, 3f))
            addView(side, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }

        blankButton = button(R.string.eyes_on_me) { lesson.setBlank(!lesson.state.blank) }
        val tools = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addMode(this, R.string.tool_pen, Mode.PEN)
            addMode(this, R.string.tool_laser, Mode.POINTER)
            addMode(this, R.string.spotlight, Mode.SPOTLIGHT)
            addMode(this, R.string.shade, Mode.SHADE)
            addView(button(R.string.undo) { lesson.undo() })
            addView(button(R.string.clear_drawing) { lesson.clear() })
            addView(blankButton)
            addView(button(R.string.done) { finish() })
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                addView(top, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(
                    HorizontalScrollView(this@PresentActivity).apply {
                        isFillViewport = true
                        addView(tools)
                    },
                )
            },
        )
        update()
    }

    private fun addMode(row: LinearLayout, text: Int, value: Mode) {
        // Pressing the spotlight or shade again puts it away.
        val button = button(text) { choose(if (mode == value) Mode.PEN else value) }
        modeButtons[value] = button
        row.addView(button)
    }

    private fun label(size: Float) = TextView(this).apply {
        setTextColor(Color.WHITE)
        textSize = size
        gravity = Gravity.CENTER
    }

    private fun button(text: Int, action: () -> Unit) = Button(this).apply {
        setText(text)
        isAllCaps = false
        highlight(this, false)
        setOnClickListener {
            action()
            update()
        }
    }

    private fun highlight(button: Button, on: Boolean) {
        button.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (on) "#FFB300" else "#33566F"))
        button.setTextColor(if (on) Color.parseColor("#0D2B45") else Color.WHITE)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "Lantaw"
        const val WIDTH = 1600
        const val HEIGHT = 900
        const val QUALITY = 85
        const val INK = "#D32F2F"
        const val FIRST_REVEAL = 0.25f
    }
}
