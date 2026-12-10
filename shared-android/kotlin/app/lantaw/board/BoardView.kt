package app.lantaw.board

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.AttributeSet
import android.util.Base64
import android.view.View
import app.lantaw.core.BoardState
import app.lantaw.core.Paper
import app.lantaw.core.Stroke
import app.lantaw.core.Tool

/**
 * Draws the classroom tools: on the TV over the video, and on the phone as the
 * surface the teacher draws on. Draws nothing when no tool is in use.
 * The browser version is sender/src/main/assets/web/board.js.
 */
class BoardView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var state: BoardState = BoardState()
        set(value) {
            field = value
            invalidate()
        }

    /** The text on the "Eyes on me" screen. */
    var blankText = "Eyes on the teacher"

    /** The 16:9 board, centred in the view. */
    private val board = RectF()

    private val fill = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val eraser = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private val path = Path()
    private val area = RectF()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

    /** Keeps a running timer moving. */
    private val tick = Runnable { invalidate() }

    /** Call after changing [state]. */
    fun refresh() = invalidate()

    /** Converts a touch position to board coordinates, 0 to 1. */
    fun toBoard(x: Float, y: Float): Pair<Float, Float> =
        ((x - board.left) / board.width()).coerceIn(0f, 1f) to ((y - board.top) / board.height()).coerceIn(0f, 1f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val width = minOf(w.toFloat(), h * 16f / 9f)
        val height = width * 9f / 16f
        board.set((w - width) / 2, (h - height) / 2, (w + width) / 2, (h + height) / 2)
    }

    override fun onDraw(canvas: Canvas) {
        removeCallbacks(tick)
        if (state.blank) {
            canvas.drawColor(Color.rgb(13, 43, 69))
            text.color = Color.WHITE
            text.textSize = board.width() / 16
            canvas.drawText(blankText, board.centerX(), board.centerY() + text.textSize / 3, text)
        } else if (state.shown) {
            if (state.paper != Paper.NONE) {
                canvas.drawColor(Color.BLACK)
                if (state.paper == Paper.SLIDE) drawSlide(canvas) else drawPaper(canvas)
            }
            drawStrokes(canvas)
            drawPageNumber(canvas)
            drawShade(canvas)
            drawSpotlight(canvas)
            drawLaser(canvas)
        }
        drawTimer(canvas)
    }

    /** The slide picture, decoded once each time it changes. */
    private var slideData: String? = null
    private var slide: Bitmap? = null

    private fun drawSlide(canvas: Canvas) {
        val data = state.image
        if (data !== slideData) {
            slideData = data
            slide = data?.let {
                try {
                    val bytes = Base64.decode(it, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } catch (e: IllegalArgumentException) {
                    null
                }
            }
        }
        val picture = slide ?: return
        val scale = minOf(board.width() / picture.width, board.height() / picture.height)
        val w = picture.width * scale
        val h = picture.height * scale
        area.set(board.centerX() - w / 2, board.centerY() - h / 2, board.centerX() + w / 2, board.centerY() + h / 2)
        canvas.drawBitmap(picture, null, area, smooth)
    }

    /** Covers the page below the point the teacher has revealed. */
    private fun drawShade(canvas: Canvas) {
        val reveal = state.reveal ?: return
        fill.color = Color.rgb(13, 43, 69)
        canvas.drawRect(board.left, board.top + reveal * board.height(), board.right, board.bottom, fill)
    }

    /** Darkens everything except a circle. */
    private fun drawSpotlight(canvas: Canvas) {
        val (x, y) = state.spot ?: return
        path.rewind()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        path.addCircle(board.left + x * board.width(), board.top + y * board.height(), board.width() / 7, Path.Direction.CW)
        fill.color = Color.argb(220, 0, 0, 0)
        canvas.drawPath(path, fill)
        path.fillType = Path.FillType.WINDING
    }

    private fun drawPaper(canvas: Canvas) {
        fill.color = Color.WHITE
        canvas.drawRect(board, fill)
        val w = board.width()
        line.xfermode = null
        when (state.paper) {
            Paper.BLANK, Paper.NONE, Paper.SLIDE -> Unit
            Paper.GRID -> squares(canvas, 16, 0)
            Paper.GRAPH -> squares(canvas, 48, 4)
            Paper.LINES -> {
                line.color = Color.rgb(150, 180, 215)
                line.strokeWidth = w / 800
                for (i in 1..8) {
                    val y = board.top + board.height() * i / 9
                    canvas.drawLine(board.left, y, board.right, y, line)
                }
            }
        }
    }

    /** [across] squares over the width; every [boldEvery]th line darker, if not zero. */
    private fun squares(canvas: Canvas, across: Int, boldEvery: Int) {
        val size = board.width() / across
        fun style(i: Int) {
            val bold = boldEvery != 0 && i % boldEvery == 0
            line.color = if (bold) Color.rgb(140, 175, 150) else Color.rgb(200, 215, 225)
            line.strokeWidth = board.width() / if (bold) 800 else 1400
        }
        for (i in 1 until across) {
            style(i)
            val x = board.left + size * i
            canvas.drawLine(x, board.top, x, board.bottom, line)
        }
        var i = 1
        while (board.top + size * i < board.bottom) {
            style(i)
            val y = board.top + size * i
            canvas.drawLine(board.left, y, board.right, y, line)
            i++
        }
    }

    private fun drawStrokes(canvas: Canvas) {
        // Its own layer, so the eraser rubs out ink but not the paper.
        val layer = canvas.saveLayer(board, null)
        canvas.clipRect(board)
        for (stroke in state.strokes) drawStroke(canvas, stroke)
        canvas.restoreToCount(layer)
    }

    private fun drawStroke(canvas: Canvas, stroke: Stroke) {
        val w = board.width()
        val points = stroke.points
        if (points.size < 2) return
        line.color = try {
            Color.parseColor(stroke.color)
        } catch (e: IllegalArgumentException) {
            Color.BLACK
        }
        line.xfermode = if (stroke.tool == Tool.ERASER) eraser else null
        line.strokeWidth = w * when (stroke.tool) {
            Tool.PEN -> 0.005f
            Tool.HIGHLIGHTER -> 0.025f
            Tool.ERASER -> 0.04f
        }
        if (stroke.tool == Tool.HIGHLIGHTER) line.alpha = 100
        path.rewind()
        path.moveTo(board.left + points[0] * w, board.top + points[1] * board.height())
        // A single touch is a dot.
        if (points.size == 2) path.rLineTo(0.1f, 0f)
        for (i in 2 until points.size - 1 step 2) {
            path.lineTo(board.left + points[i] * w, board.top + points[i + 1] * board.height())
        }
        canvas.drawPath(path, line)
        line.xfermode = null
    }

    private fun drawPageNumber(canvas: Canvas) {
        // Never over a file: it would cover the teacher's own page.
        if (state.pageCount < 2 || state.paper == Paper.SLIDE) return
        text.color = Color.rgb(110, 120, 130)
        text.textSize = board.width() / 45
        canvas.drawText(
            "${state.page} / ${state.pageCount}",
            board.right - text.textSize * 2.5f, board.bottom - text.textSize, text,
        )
    }

    private fun drawLaser(canvas: Canvas) {
        val (x, y) = state.laser ?: return
        val cx = board.left + x * board.width()
        val cy = board.top + y * board.height()
        fill.color = Color.argb(80, 255, 30, 30)
        canvas.drawCircle(cx, cy, board.width() / 45, fill)
        fill.color = Color.rgb(255, 30, 30)
        canvas.drawCircle(cx, cy, board.width() / 110, fill)
    }

    private fun drawTimer(canvas: Canvas) {
        val mode = state.timerMode ?: return
        val value = state.timerValue()
        val label = "%d:%02d".format(value / 60, value % 60)
        text.textSize = board.width() / 14
        val half = text.measureText(label) / 2 + text.textSize / 3
        val cx = board.right - half - board.width() / 60
        val top = board.top + board.width() / 60
        fill.color = when {
            mode == "down" && value <= 10 -> Color.rgb(200, 30, 30)
            mode == "down" && value <= 60 -> Color.rgb(255, 179, 0)
            else -> Color.argb(220, 13, 43, 69)
        }
        canvas.drawRoundRect(cx - half, top, cx + half, top + text.textSize * 1.35f, 16f, 16f, fill)
        text.color = if (mode == "down" && value in 11..60) Color.BLACK else Color.WHITE
        canvas.drawText(label, cx, top + text.textSize, text)
        postDelayed(tick, 250)
    }
}
