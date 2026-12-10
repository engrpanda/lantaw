package app.lantaw.sender

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import java.io.Closeable
import java.io.IOException
import kotlin.math.max

/**
 * The pages of what the teacher is presenting: a PDF, or one or more pictures.
 * Use from one thread at a time.
 */
abstract class Slides : Closeable {
    abstract val count: Int

    /** Page [index] (from 0), fitted within the given size. */
    abstract fun render(index: Int, maxWidth: Int, maxHeight: Int): Bitmap

    override fun close() = Unit

    companion object {
        /**
         * @throws IOException if the file cannot be read.
         * @throws SecurityException if the PDF has a password.
         */
        fun open(context: Context, files: List<Uri>): Slides {
            val resolver = context.contentResolver
            return if (resolver.getType(files.first()) == "application/pdf") {
                Pdf(resolver, files.first())
            } else {
                Pictures(resolver, files)
            }
        }
    }

    private class Pdf(resolver: ContentResolver, file: Uri) : Slides() {
        private val renderer = PdfRenderer(
            resolver.openFileDescriptor(file, "r") ?: throw IOException("Cannot open $file"),
        )

        override val count get() = renderer.pageCount

        override fun render(index: Int, maxWidth: Int, maxHeight: Int): Bitmap {
            val page = renderer.openPage(index)
            try {
                val scale = minOf(maxWidth.toFloat() / page.width, maxHeight.toFloat() / page.height)
                val bitmap = Bitmap.createBitmap(
                    max(1, (page.width * scale).toInt()), max(1, (page.height * scale).toInt()), Bitmap.Config.ARGB_8888,
                )
                // PDF pages are see-through where nothing is printed.
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bitmap
            } finally {
                page.close()
            }
        }

        override fun close() = renderer.close()
    }

    private class Pictures(private val resolver: ContentResolver, private val files: List<Uri>) : Slides() {
        override val count get() = files.size

        override fun render(index: Int, maxWidth: Int, maxHeight: Int): Bitmap {
            val file = files[index]
            fun fit(width: Int, height: Int) = minOf(1f, maxWidth.toFloat() / width, maxHeight.toFloat() / height)

            // This also turns photos the right way up.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val scale = fit(info.size.width, info.size.height)
                    decoder.setTargetSize(
                        max(1, (info.size.width * scale).toInt()), max(1, (info.size.height * scale).toInt()),
                    )
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            read(file, bounds)
            val options = BitmapFactory.Options()
            options.inSampleSize = max(1, (1 / fit(max(1, bounds.outWidth), max(1, bounds.outHeight))).toInt())
            return read(file, options) ?: throw IOException("Not a picture: $file")
        }

        private fun read(file: Uri, options: BitmapFactory.Options): Bitmap? =
            (resolver.openInputStream(file) ?: throw IOException("Cannot open $file"))
                .use { BitmapFactory.decodeStream(it, null, options) }
    }
}
