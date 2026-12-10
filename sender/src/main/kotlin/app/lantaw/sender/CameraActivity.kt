package app.lantaw.sender

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import app.lantaw.board.BoardView
import app.lantaw.core.Tool
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

/**
 * Document camera: the TV shows what the back camera sees instead of the phone's
 * screen, and the teacher can draw on it. The camera runs only while this is open.
 */
class CameraActivity : Activity() {
    private val lesson = Classroom.lesson
    private var stream: ScreenStream? = null
    private var camera: DocumentCamera? = null
    private lateinit var preview: SurfaceViewRenderer
    private lateinit var ink: BoardView
    private lateinit var freezeButton: Button
    private lateinit var zoomButton: Button
    private lateinit var pointerButton: Button
    private var pointing = false
    private var zoomStep = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        preview = SurfaceViewRenderer(this)
        ink = BoardView(this).apply {
            state = lesson.state
            blankText = getString(R.string.blank_text)
            setOnTouchListener { _, event -> touch(event) }
        }
        freezeButton = button(R.string.freeze) {
            camera?.let { it.frozen = !it.frozen }
        }
        zoomButton = button(R.string.zoom) {
            zoomStep = (zoomStep + 1) % ZOOMS.size
            camera?.zoom = ZOOMS[zoomStep]
        }
        pointerButton = button(R.string.tool_laser) { pointing = !pointing }
        val buttons = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            addView(freezeButton)
            addView(zoomButton)
            addView(button(R.string.rotate) { camera?.let { it.turn += 90 } })
            addView(pointerButton)
            addView(button(R.string.undo) { lesson.undo() })
            addView(button(R.string.clear_drawing) { lesson.clear() })
            addView(button(R.string.done) { finish() })
        }
        val picture = FrameLayout(this).apply {
            addView(preview, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            addView(ink, MATCH_PARENT, MATCH_PARENT)
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                fitsSystemWindows = true
                setBackgroundColor(Color.BLACK)
                addView(picture, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(
                    HorizontalScrollView(this@CameraActivity).apply {
                        isFillViewport = true
                        addView(buttons)
                    },
                )
            },
        )
        update()
    }

    override fun onStart() {
        super.onStart()
        val current = Classroom.stream
        if (current == null) {
            finish()
            return
        }
        stream = current
        preview.init(current.eglContext, null)
        preview.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        try {
            camera = current.startCamera { runOnUiThread { fail() } }
        } catch (e: RuntimeException) {
            fail()
        }
        current.addSink(preview)
        camera?.zoom = ZOOMS[zoomStep]
        // Casting can stop while this is open; let go of the camera before it does.
        Classroom.onCastEnding = {
            close()
            finish()
        }
        Classroom.onVideoSourceChanged?.invoke()
        lesson.overCamera(true)
        lesson.show(true)
        update()
    }

    override fun onStop() {
        close()
        super.onStop()
    }

    private fun close() {
        val current = stream ?: return
        stream = null
        camera = null
        Classroom.onCastEnding = null
        lesson.end()
        lesson.laserOff()
        lesson.show(false)
        lesson.overCamera(false)
        current.removeSink(preview)
        current.stopCamera()
        preview.release()
        Classroom.onVideoSourceChanged?.invoke()
    }

    private fun fail() {
        Toast.makeText(this, R.string.camera_failed, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun touch(event: MotionEvent): Boolean {
        val (x, y) = ink.toBoard(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (pointing) lesson.laser(x, y) else lesson.begin(Tool.PEN, INK, x, y)
            MotionEvent.ACTION_MOVE -> if (pointing) lesson.laser(x, y) else lesson.extend(x, y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (pointing) lesson.laserOff() else lesson.end()
        }
        ink.refresh()
        return true
    }

    private fun update() {
        ink.refresh()
        val frozen = camera?.frozen == true
        freezeButton.setText(if (frozen) R.string.unfreeze else R.string.freeze)
        highlight(freezeButton, frozen)
        highlight(pointerButton, pointing)
        zoomButton.text = getString(R.string.zoom_level, ZOOMS[zoomStep].toString().removeSuffix(".0"))
    }

    private fun button(label: Int, action: () -> Unit) = Button(this).apply {
        setText(label)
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

    private companion object {
        const val INK = "#D32F2F"
        val ZOOMS = floatArrayOf(1f, 1.5f, 2f, 3f)
    }
}
