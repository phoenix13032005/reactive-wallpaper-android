package com.reactivewallpaper.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight, visibility-scoped AudioRecord spectrum & RMS analyzer.
 * Gated behind RECORD_AUDIO permission and user opt-in; immediately stops on stop().
 */
class MicSpectrumController(
    private val context: Context,
    private val onSpectrum: (bins: FloatArray, rms: Float) -> Unit,
    private val onUnavailable: () -> Unit
) {
    companion object {
        private const val TAG = "MicSpectrumController"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 256
        private const val BIN_COUNT = 24
        private const val EMA_ALPHA = 0.35f
        private val BAND_FREQS = floatArrayOf(
            70f, 100f, 140f, 190f, 250f, 320f, 410f, 520f,
            660f, 830f, 1050f, 1300f, 1600f, 2000f, 2450f, 3000f,
            3600f, 4300f, 5000f, 5700f, 6300f, 6900f, 7400f, 7800f
        )
    }

    @Volatile
    private var isRunning = false
    private var workerThread: Thread? = null
    private val smoothedBins = FloatArray(BIN_COUNT)
    private var smoothedRms = 0f

    fun start() {
        if (isRunning) return
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            onUnavailable()
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onUnavailable()
            return
        }

        isRunning = true
        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runCaptureLoop(maxOf(minBuf, FRAME_SAMPLES * 4))
        }, "ReactiveMicSpectrum").apply { start() }
    }

    fun stop() {
        isRunning = false
        workerThread?.interrupt()
        workerThread = null
    }

    private fun runCaptureLoop(bufferSizeBytes: Int) {
        var recorder: AudioRecord? = null
        try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSizeBytes
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                onUnavailable()
                return
            }

            recorder.startRecording()
            val pcm = ShortArray(FRAME_SAMPLES)
            val normalized = FloatArray(FRAME_SAMPLES)
            val coeffs = FloatArray(BIN_COUNT) { idx ->
                val omega = (2.0 * PI * BAND_FREQS[idx] / SAMPLE_RATE).toFloat()
                (2.0 * cos(omega.toDouble())).toFloat()
            }

            while (isRunning && !Thread.currentThread().isInterrupted) {
                val read = recorder.read(pcm, 0, FRAME_SAMPLES)
                if (read <= 0) continue

                var sumSq = 0f
                for (i in 0 until read) {
                    val v = pcm[i] / 32768f
                    normalized[i] = v
                    sumSq += v * v
                }
                val rms = min(1f, sqrt(sumSq / read) * 3.5f)
                smoothedRms += (rms - smoothedRms) * EMA_ALPHA

                for (b in 0 until BIN_COUNT) {
                    val coeff = coeffs[b]
                    var s0 = 0f
                    var s1 = 0f
                    var s2 = 0f
                    for (i in 0 until read) {
                        s0 = normalized[i] + coeff * s1 - s2
                        s2 = s1
                        s1 = s0
                    }
                    val power = (s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0f)
                    val mag = min(1f, (sqrt(power) / (read * 0.25f)))
                    smoothedBins[b] += (mag - smoothedBins[b]) * EMA_ALPHA
                }

                onSpectrum(smoothedBins.copyOf(), smoothedRms)
            }
        } catch (t: Throwable) {
            if (isRunning) {
                Log.w(TAG, "Mic capture stopped with error", t)
                onUnavailable()
            }
        } finally {
            try {
                recorder?.stop()
            } catch (_: Throwable) {}
            try {
                recorder?.release()
            } catch (_: Throwable) {}
        }
    }
}
