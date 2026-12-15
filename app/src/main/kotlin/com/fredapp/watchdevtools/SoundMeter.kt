/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler

private const val SOUND_SAMPLE_RATE_HZ = 16_000
private const val SOUND_CHUNK_MS = 150
private const val SOUND_SMOOTHING_ALPHA = 0.35

/**
 * On-demand ambient sound level (~dB) reader backed by [AudioRecord].
 * Only runs while explicitly started and must be stopped in `Activity.onPause()`.
 */
internal class SoundMeter(
    private val mainHandler: Handler,
    private val onSample: (db: Double, peakDb: Double) -> Unit,
    private val onUnavailable: () -> Unit,
) {
    @Volatile
    var isRunning: Boolean = false
        private set

    var lastDb: Double = 0.0
        private set

    var peakDb: Double = 0.0
        private set

    var hasSample: Boolean = false
        private set

    private var workerThread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (isRunning) return
        val previousThread = workerThread
        isRunning = true
        lastDb = 0.0
        peakDb = 0.0
        hasSample = false

        val worker = Thread({
            try {
                previousThread?.join(250)
            } catch (_: InterruptedException) {
                return@Thread
            }
            val minBuf = AudioRecord.getMinBufferSize(
                SOUND_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) {
                failUnavailable()
                return@Thread
            }
            val chunkSamples = SOUND_SAMPLE_RATE_HZ * SOUND_CHUNK_MS / 1000
            val bufferBytes = maxOf(minBuf, chunkSamples * 2)
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SOUND_SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    failUnavailable()
                    return@Thread
                }
                recorder.startRecording()
                val samples = ShortArray(chunkSamples)
                var smoothedDb = Double.NaN
                var maxDb = 0.0
                var framesRead = 0
                while (isRunning) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read <= 0) break
                    val rawDb = computeSoundDbEstimate(samples, read)
                    framesRead++
                    // Skip the initial mic-open transient before tracking peak level.
                    if (framesRead == 1) continue
                    smoothedDb = if (smoothedDb.isNaN()) {
                        rawDb
                    } else {
                        SOUND_SMOOTHING_ALPHA * rawDb + (1.0 - SOUND_SMOOTHING_ALPHA) * smoothedDb
                    }
                    if (smoothedDb > maxDb) maxDb = smoothedDb
                    val uiDb = smoothedDb
                    val uiPeak = maxDb
                    mainHandler.post {
                        if (!isRunning) return@post
                        lastDb = uiDb
                        peakDb = uiPeak
                        hasSample = true
                        onSample(uiDb, uiPeak)
                    }
                }
            } catch (_: SecurityException) {
                failUnavailable()
            } catch (_: IllegalStateException) {
                failUnavailable()
            } finally {
                try {
                    if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                } catch (_: IllegalStateException) {
                    // Recorder may already be stopped by the audio HAL on error.
                }
                recorder?.release()
            }
        }, "wdt-db-meter").apply {
            isDaemon = true
        }
        workerThread = worker
        worker.start()
    }

    fun stop() {
        isRunning = false
    }

    private fun failUnavailable() {
        isRunning = false
        mainHandler.post(onUnavailable)
    }
}
