package app.lantaw.sender

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import kotlin.math.max

/**
 * The sound the phone is playing (videos, music, games), for the TV.
 *
 * WebRTC expects a microphone. [module] has the microphone switched off, and each
 * time WebRTC asks for sound we hand it what the phone is playing instead.
 * Apps can refuse to be recorded; those stay silent on the TV.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class PhoneSound(context: Context) {
    @Volatile private var record: AudioRecord? = null

    val module: JavaAudioDeviceModule = JavaAudioDeviceModule.builder(context.applicationContext)
        .setSampleRate(SAMPLE_RATE)
        .setUseHardwareAcousticEchoCanceler(false)
        .setUseHardwareNoiseSuppressor(false)
        .setAudioBufferCallback { buffer, _, _, _, _, timeNs ->
            fill(buffer)
            timeNs
        }
        .createAudioDeviceModule()
        .also { it.setAudioRecordEnabled(false) }

    /** Begins listening to the phone. Needs the screen capture to be running. */
    @SuppressLint("MissingPermission") // Checked by [allowed].
    fun start(projection: MediaProjection) {
        try {
            val playing = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val smallest = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            )
            record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(max(smallest * 2, MIN_BUFFER))
                .setAudioPlaybackCaptureConfig(playing)
                .build()
                .also { it.startRecording() }
        } catch (e: RuntimeException) {
            // The picture still works without sound.
            Log.w(TAG, "Could not capture the phone's sound", e)
        }
    }

    /** Call after the connection that used [module] has been disposed. */
    fun release() {
        module.release()
        record?.release()
        record = null
    }

    /** Called by WebRTC for every 10 ms of sound; waiting for the phone sets the pace. */
    private fun fill(buffer: ByteBuffer) {
        val size = buffer.capacity()
        val read = record?.read(buffer, size) ?: 0
        if (read == size) return
        for (i in max(read, 0) until size) buffer.put(i, 0)
        if (read <= 0) Thread.sleep(10)
    }

    companion object {
        private const val TAG = "Lantaw"
        private const val SAMPLE_RATE = 48_000
        private const val MIN_BUFFER = 8 * 1024

        /** Android 10 added this, and it needs the same permission as recording. */
        fun allowed(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}
