package com.reactivewallpaper.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.Visualizer
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight, visibility-scoped audio analyzer supporting both:
 * 1) System music/media output mix via Visualizer(0)
 * 2) Microphone input via AudioRecord
 *
 * Gated behind RECORD_AUDIO permission and user opt-in; immediately stops on stop().
 */
class MicSpectrumController(
    private val context: Context,
    private val onSpectrum: (bins: FloatArray, waveform: FloatArray, rms: Float, source: String) -> Unit,
    private val onUnavailable: () -> Unit
) {
    companion object {
        private const val TAG = "MicSpectrumController"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 256
        private const val BIN_COUNT = 24
        private const val WAVEFORM_POINTS = 64
        private const val EMA_ALPHA = 0.35f
        private const val MUSIC_ACTIVE_THRESHOLD = 0.015f
        private val BAND_FREQS = floatArrayOf(
            70f, 100f, 140f, 190f, 250f, 320f, 410f, 520f,
            660f, 830f, 1050f, 1300f, 1600f, 2000f, 2450f, 3000f,
            3600f, 4300f, 5000f, 5700f, 6300f, 6900f, 7400f, 7800f
        )
    }

    @Volatile
    private var isRunning = false
    private var workerThread: Thread? = null
    private val smoothedMicBins = FloatArray(BIN_COUNT)
    private val smoothedMusicBins = FloatArray(BIN_COUNT)
    private var smoothedMicRms = 0f
    private var smoothedMusicRms = 0f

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

        isRunning = true
        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runCaptureLoop(maxOf(minBuf, FRAME_SAMPLES * 4))
        }, "ReactiveAudioWaveform").apply { start() }
    }

    fun stop() {
        isRunning = false
        workerThread?.interrupt()
        workerThread = null
    }

    private fun runCaptureLoop(bufferSizeBytes: Int) {
        var recorder: AudioRecord? = null
        var visualizer: Visualizer? = null
        try {
            visualizer = try {
                Visualizer(0).apply {
                    enabled = false
                    val range = Visualizer.getCaptureSizeRange()
                    captureSize = 1024.coerceIn(range[0], range[1])
                    enabled = true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "System Visualizer(0) unavailable; falling back to mic only", t)
                null
            }

            if (bufferSizeBytes > 0) {
                recorder = try {
                    AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufferSizeBytes
                    ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                } catch (t: Throwable) {
                    Log.w(TAG, "AudioRecord mic unavailable", t)
                    null
                }
            }

            if (recorder == null && visualizer == null) {
                onUnavailable()
                return
            }

            recorder?.startRecording()
            val pcm = ShortArray(FRAME_SAMPLES)
            val normalized = FloatArray(FRAME_SAMPLES)
            val micWaveform = FloatArray(WAVEFORM_POINTS)
            val musicWaveform = FloatArray(WAVEFORM_POINTS)

            val visSize = visualizer?.captureSize ?: 0
            val visWaveBytes = if (visSize > 0) ByteArray(visSize) else ByteArray(0)
            val visFftBytes = if (visSize > 0) ByteArray(visSize) else ByteArray(0)

            val coeffs = FloatArray(BIN_COUNT) { idx ->
                val omega = (2.0 * PI * BAND_FREQS[idx] / SAMPLE_RATE).toFloat()
                (2.0 * cos(omega.toDouble())).toFloat()
            }

            while (isRunning && !Thread.currentThread().isInterrupted) {
                var musicActive = false
                if (visualizer != null && visWaveBytes.isNotEmpty()) {
                    val waveStatus = visualizer.getWaveForm(visWaveBytes)
                    val fftStatus = visualizer.getFft(visFftBytes)
                    if (waveStatus == Visualizer.SUCCESS) {
                        var sumSq = 0f
                        val step = maxOf(1, visWaveBytes.size / WAVEFORM_POINTS)
                        for (w in 0 until WAVEFORM_POINTS) {
                            val idx = (w * step).coerceAtMost(visWaveBytes.size - 1)
                            val sample = ((visWaveBytes[idx].toInt() and 0xFF) - 128) / 128f
                            musicWaveform[w] = sample.coerceIn(-1f, 1f)
                            sumSq += sample * sample
                        }
                        val rms = min(1f, sqrt(sumSq / WAVEFORM_POINTS) * 2.8f)
                        smoothedMusicRms += (rms - smoothedMusicRms) * EMA_ALPHA
                        musicActive = smoothedMusicRms > MUSIC_ACTIVE_THRESHOLD
                    }
                    if (fftStatus == Visualizer.SUCCESS && visFftBytes.size >= 4) {
                        val pairCount = (visFftBytes.size / 2) - 1
                        for (b in 0 until BIN_COUNT) {
                            val startBin = 1 + (b * pairCount) / BIN_COUNT
                            val endBin = (1 + ((b + 1) * pairCount) / BIN_COUNT).coerceAtLeast(startBin + 1)
                            var peak = 0f
                            for (k in startBin until endBin.coerceAtMost(pairCount + 1)) {
                                val r = visFftBytes[k * 2].toFloat()
                                val im = visFftBytes[k * 2 + 1].toFloat()
                                val mag = min(1f, hypot(r, im) / 48f)
                                if (mag > peak) peak = mag
                            }
                            smoothedMusicBins[b] += (peak - smoothedMusicBins[b]) * EMA_ALPHA
                        }
                    }
                }

                var hasMicRead = false
                if (recorder != null) {
                    val read = recorder.read(pcm, 0, FRAME_SAMPLES)
                    if (read > 0) {
                        hasMicRead = true
                        var sumSq = 0f
                        for (i in 0 until read) {
                            val v = pcm[i] / 32768f
                            normalized[i] = v
                            sumSq += v * v
                        }
                        val step = maxOf(1, read / WAVEFORM_POINTS)
                        for (w in 0 until WAVEFORM_POINTS) {
                            val idx = (w * step).coerceAtMost(read - 1)
                            micWaveform[w] = (normalized[idx] * 2.2f).coerceIn(-1f, 1f)
                        }
                        val rms = min(1f, sqrt(sumSq / read) * 3.5f)
                        smoothedMicRms += (rms - smoothedMicRms) * EMA_ALPHA

                        for (b in 0 until BIN_COUNT) {
                            val coeff = coeffs[b]
                            var s0: Float
                            var s1 = 0f
                            var s2 = 0f
                            for (i in 0 until read) {
                                s0 = normalized[i] + coeff * s1 - s2
                                s2 = s1
                                s1 = s0
                            }
                            val power = (s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0f)
                            val mag = min(1f, (sqrt(power) / (read * 0.25f)))
                            smoothedMicBins[b] += (mag - smoothedMicBins[b]) * EMA_ALPHA
                        }
                    }
                } else {
                    Thread.sleep(24)
                }

                if (musicActive) {
                    onSpectrum(smoothedMusicBins.copyOf(), musicWaveform.copyOf(), smoothedMusicRms, "music")
                } else if (hasMicRead) {
                    onSpectrum(smoothedMicBins.copyOf(), micWaveform.copyOf(), smoothedMicRms, "mic")
                } else if (visualizer != null) {
                    onSpectrum(smoothedMusicBins.copyOf(), musicWaveform.copyOf(), smoothedMusicRms, "music")
                }
            }
        } catch (t: Throwable) {
            if (isRunning && t !is InterruptedException) {
                Log.w(TAG, "Audio capture stopped with error", t)
                onUnavailable()
            }
        } finally {
            try {
                visualizer?.enabled = false
            } catch (_: Throwable) {}
            try {
                visualizer?.release()
            } catch (_: Throwable) {}
            try {
                recorder?.stop()
            } catch (_: Throwable) {}
            try {
                recorder?.release()
            } catch (_: Throwable) {}
        }
    }
}
