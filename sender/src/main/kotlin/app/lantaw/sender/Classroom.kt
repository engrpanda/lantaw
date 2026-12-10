package app.lantaw.sender

import app.lantaw.core.Lesson

/**
 * The current lesson, shared between the tools screen and the casting service.
 * It outlives a dropped connection, so drawings come back. Main thread only.
 */
object Classroom {
    val lesson = Lesson()

    /** Called when a screen connects or goes away, and when casting stops. */
    var onChange: (() -> Unit)? = null

    /** The video being sent, while casting. The document camera feeds into it. */
    var stream: ScreenStream? = null

    /** Lets the camera screen let go of the video before casting shuts it down. */
    var onCastEnding: (() -> Unit)? = null

    /** The video switched between screen and camera, which have different shapes. */
    var onVideoSourceChanged: (() -> Unit)? = null

    /** True while a screen that can show the tools is connected. */
    val connected get() = lesson.send != null

    fun connect(send: (String) -> Unit) {
        lesson.snapshot().forEach(send)
        lesson.send = send
        onChange?.invoke()
    }

    fun disconnect() {
        lesson.send = null
        onChange?.invoke()
    }

    /** Casting stopped: keep the pages, but not the timer or a blanked screen. */
    fun end() {
        disconnect()
        lesson.overCamera(false)
        lesson.leaveSlides(forget = true)
        lesson.spotlightOff()
        lesson.shadeOff()
        lesson.show(false)
        lesson.setBlank(false)
        lesson.stopTimer()
        lesson.laserOff()
    }
}
