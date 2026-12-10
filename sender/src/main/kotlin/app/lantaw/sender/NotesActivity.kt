package app.lantaw.sender

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.lantaw.board.BoardView
import app.lantaw.core.BoardState
import app.lantaw.core.NotesServer
import app.lantaw.core.localIpAddress
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Turns the lesson's drawings into a PDF. The TV shows a QR code that students
 * scan to download it from this phone; the teacher can also save it.
 * Sharing lasts as long as this screen is open.
 */
class NotesActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val lesson = Classroom.lesson
    private var pdf: ByteArray? = null
    private var server: NotesServer? = null

    private lateinit var status: TextView
    private lateinit var code: ImageView
    private lateinit var address: TextView
    private lateinit var saveButton: Button

    private val saveTo = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { file ->
        val data = pdf
        if (file == null || data == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(file)!!.use { it.write(data) }
            toast(R.string.notes_saved)
        } catch (e: IOException) {
            Log.w(TAG, "Could not save", e)
            toast(R.string.notes_not_saved)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildScreen()

        val pages = lesson.notes()
        if (pages.isEmpty()) {
            toast(R.string.no_notes)
            finish()
            return
        }
        status.setText(R.string.making_notes)
        val context = applicationContext
        thread {
            val result = try {
                makePdf(context, pages)
            } catch (e: Exception) {
                Log.w(TAG, "Could not make the notes", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "The notes are too large", e)
                null
            }
            main.post { if (!isDestroyed) ready(result, pages.size) }
        }
    }

    private fun ready(data: ByteArray?, pageCount: Int) {
        if (data == null) {
            toast(R.string.notes_not_saved)
            finish()
            return
        }
        pdf = data
        saveButton.visibility = View.VISIBLE
        val pages = resources.getQuantityString(R.plurals.pages, pageCount, pageCount)

        val ip = localIpAddress()
        val shared = NotesServer(data)
        try {
            if (ip == null) throw IOException("No network")
            shared.start()
        } catch (e: IOException) {
            Log.w(TAG, "Could not share", e)
            status.text = getString(R.string.notes_no_network, pages)
            return
        }
        server = shared
        val link = "http://$ip:${shared.port}${shared.path}"
        status.text = getString(R.string.notes_scan, pages)
        val qr = qrCode(link, 600)
        code.setImageBitmap(qr)
        code.visibility = View.VISIBLE
        address.text = link

        // The TV shows it big enough to scan from the back row.
        lesson.showSlide(1, 1, poster(qr, link))
        lesson.show(true)
    }

    override fun onDestroy() {
        server?.stop()
        if (isFinishing && server != null) {
            lesson.show(false)
            lesson.leaveSlides(forget = true)
        }
        super.onDestroy()
    }

    /** One page of the PDF per page of notes, drawn exactly as the TV draws them. */
    private fun makePdf(context: Context, pages: List<BoardState>): ByteArray {
        val view = BoardView(context)
        view.layout(0, 0, WIDTH, HEIGHT)
        // The PDF only reads the pictures when it is written, so each page needs its own.
        val pictures = ArrayList<Bitmap>()
        val document = PdfDocument()
        try {
            pages.forEachIndexed { index, state ->
                view.state = state
                val picture = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.RGB_565)
                pictures.add(picture)
                view.draw(Canvas(picture))
                val page = document.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, index + 1).create())
                page.canvas.drawBitmap(picture, null, Rect(0, 0, PAGE_WIDTH, PAGE_HEIGHT), Paint(Paint.FILTER_BITMAP_FLAG))
                document.finishPage(page)
            }
            return ByteArrayOutputStream().also { document.writeTo(it) }.toByteArray()
        } finally {
            document.close()
            pictures.forEach { it.recycle() }
        }
    }

    private fun qrCode(text: String, size: Int): Bitmap {
        val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size) { if (bits.get(it % size, it / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
    }

    /** The picture for the TV, as a base64 JPEG. */
    private fun poster(qr: Bitmap, link: String): String {
        val picture = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawColor(Color.WHITE)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(13, 43, 69)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            textSize = 72f
        }
        canvas.drawText(getString(R.string.poster_title), WIDTH / 2f, 100f, text)
        canvas.drawBitmap(qr, null, Rect(WIDTH / 2 - 300, 135, WIDTH / 2 + 300, 735), null)
        text.textSize = 40f
        text.isFakeBoldText = false
        canvas.drawText(getString(R.string.poster_wifi), WIDTH / 2f, 795f, text)
        canvas.drawText(link, WIDTH / 2f, 860f, text)
        val bytes = ByteArrayOutputStream()
        picture.compress(Bitmap.CompressFormat.JPEG, 92, bytes)
        picture.recycle()
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private fun buildScreen() {
        status = label(18f)
        code = ImageView(this).apply {
            visibility = View.GONE
            adjustViewBounds = true
            maxHeight = dp(280)
            contentDescription = getString(R.string.poster_title)
        }
        address = label(14f).apply { setTextIsSelectable(true) }
        saveButton = Button(this).apply {
            setText(R.string.save_to_phone)
            minHeight = dp(64)
            visibility = View.GONE
            setOnClickListener { saveTo.launch(NotesServer.FILE_NAME) }
        }
        val done = Button(this).apply {
            setText(R.string.done)
            minHeight = dp(64)
            setOnClickListener { finish() }
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(status, MATCH_PARENT, WRAP_CONTENT)
            addView(code, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(16) })
            addView(address, MATCH_PARENT, WRAP_CONTENT)
            addView(saveButton, MATCH_PARENT, WRAP_CONTENT)
            addView(done, MATCH_PARENT, WRAP_CONTENT)
        }
        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                fitsSystemWindows = true
                addView(column)
            },
        )
    }

    private fun label(size: Float) = TextView(this).apply {
        setTextColor(Color.WHITE)
        textSize = size
        gravity = Gravity.CENTER
        setPadding(0, dp(8), 0, dp(8))
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "Lantaw"
        const val WIDTH = 1600
        const val HEIGHT = 900
        const val PAGE_WIDTH = 960
        const val PAGE_HEIGHT = 540
    }
}
