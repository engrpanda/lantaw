package app.lantaw.sender

/** What the casting service is doing, for the screen to show. Main thread only. */
sealed class CastState {
    data object Idle : CastState()
    data class Connecting(val tvName: String) : CastState()
    data class Casting(val tvName: String) : CastState()
    data class Reconnecting(val tvName: String) : CastState()

    /** The web server is up. [address] is null when the phone is not on a network. */
    data class BrowserWaiting(val address: String?, val code: String) : CastState()

    data object BrowserCasting : CastState()

    /** Playing on the TV's built-in player. */
    data class TvPlaying(val tvName: String) : CastState()

    /** [message] is a string resource telling the user how to fix the problem. */
    data class Failed(val message: Int) : CastState()

    companion object {
        var current: CastState = Idle
            set(value) {
                field = value
                observer?.invoke(value)
            }

        var observer: ((CastState) -> Unit)? = null
    }
}
