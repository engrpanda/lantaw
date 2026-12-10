package app.lantaw.sender

import android.content.Context
import android.util.Log
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame

/**
 * The phone's back camera, for showing a book or worksheet on the TV. Frames go
 * to [target] after zooming and turning. Can hold a still picture.
 *
 * Create, change and [stop] on the main thread. [onError] runs on a camera thread.
 * @throws RuntimeException if the phone has no usable camera.
 */
class DocumentCamera(
    context: Context,
    eglContext: EglBase.Context,
    private val target: CapturerObserver,
    onError: () -> Unit,
) {
    private val helper = SurfaceTextureHelper.create("LantawCamera", eglContext)
    private val capturer: CameraVideoCapturer

    @Volatile var zoom = 1f
        set(value) {
            field = value
            refresh()
        }

    /** Extra rotation in degrees: 0, 90, 180 or 270. */
    @Volatile var turn = 0
        set(value) {
            field = value % 360
            refresh()
        }

    @Volatile var frozen = false

    /** The held picture. Only touched on the camera thread. */
    private var still: VideoFrame.Buffer? = null
    private var stillRotation = 0

    init {
        val enumerator = Camera2Enumerator(context)
        val names = enumerator.deviceNames
        val name = names.firstOrNull { enumerator.isBackFacing(it) } ?: names.firstOrNull()
        checkNotNull(name) { "No camera" }
        capturer = enumerator.createCapturer(name, object : CameraVideoCapturer.CameraEventsHandler {
            override fun onCameraError(error: String) {
                Log.e(TAG, "Camera: $error")
                onError()
            }

            override fun onCameraDisconnected() = onError()
            override fun onCameraFreezed(error: String) = onError()
            override fun onCameraOpening(name: String) = Unit
            override fun onFirstFrameAvailable() = Unit
            override fun onCameraClosed() = Unit
        })
        capturer.initialize(helper, context.applicationContext, object : CapturerObserver {
            override fun onCapturerStarted(success: Boolean) {
                if (!success) onError()
            }

            override fun onCapturerStopped() = Unit

            override fun onFrameCaptured(frame: VideoFrame) = frame(frame)
        })
        capturer.startCapture(WIDTH, HEIGHT, FPS)
    }

    private fun frame(frame: VideoFrame) {
        if (!frozen) {
            still?.release()
            still = null
            emit(frame.buffer, frame.rotation)
        } else if (still == null) {
            // A copy: holding on to the camera's own buffer would stall the camera.
            still = frame.buffer.toI420()
            stillRotation = frame.rotation
            still?.let { emit(it, stillRotation) }
        }
    }

    /** Sends the held picture again. A live camera needs no help. */
    fun refresh() {
        helper.handler.post { still?.let { emit(it, stillRotation) } }
    }

    private fun emit(buffer: VideoFrame.Buffer, rotation: Int) {
        val width = (buffer.width / zoom).toInt() / 2 * 2
        val height = (buffer.height / zoom).toInt() / 2 * 2
        val zoomed = buffer.cropAndScale(
            (buffer.width - width) / 2, (buffer.height - height) / 2, width, height, buffer.width, buffer.height,
        )
        val frame = VideoFrame(zoomed, (rotation + turn) % 360, System.nanoTime())
        target.onFrameCaptured(frame)
        frame.release()
    }

    fun stop() {
        capturer.stopCapture()
        capturer.dispose()
        helper.handler.post {
            still?.release()
            still = null
        }
        helper.dispose()
    }

    companion object {
        private const val TAG = "Lantaw"
        const val WIDTH = 1280
        const val HEIGHT = 720
        private const val FPS = 30
    }
}
