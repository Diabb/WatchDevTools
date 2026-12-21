/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import java.util.concurrent.atomic.AtomicBoolean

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
    private val recorderLock = Any()
    private var activeRecorder: AudioRecord? = null
    private var currentSession: AtomicBoolean? = null
    private var workerThread: Thread? = null
    private val resetPeakRequested = AtomicBoolean(false)

    val isRunning: Boolean
        get() = currentSession?.get() == true

    var lastDb: Double = 0.0
        private set

    var peakDb: Double = 0.0
        private set

    var hasSample: Boolean = false
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        if (isRunning) return
        val previousThread = workerThread
        val sessionRunning = AtomicBoolean(true)
        currentSession = sessionRunning
        lastDb = 0.0
        peakDb = 0.0
        hasSample = false
        resetPeakRequested.set(false)

        val worker = Thread({
            try {
                previousThread?.join(500)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (!sessionRunning.get()) return@Thread
            val minBuf = AudioRecord.getMinBufferSize(
                SOUND_SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) {
                failUnavailable(sessionRunning)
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
                    failUnavailable(sessionRunning)
                    return@Thread
                }
                synchronized(recorderLock) {
                    if (!sessionRunning.get()) return@Thread
                    activeRecorder = recorder
                    recorder.startRecording()
                }
                val samples = ShortArray(chunkSamples)
                var smoothedDb = Double.NaN
                var maxDb = 0.0
                var framesRead = 0
                while (sessionRunning.get()) {
                    val read = recorder.read(samples, 0, samples.size)
                    if (read <= 0 || !sessionRunning.get()) break
                    val rawDb = computeSoundDbEstimate(samples, read)
                    framesRead++
                    // Skip the initial mic-open transient before tracking peak level.
                    if (framesRead == 1) continue
                    smoothedDb = if (smoothedDb.isNaN()) {
                        rawDb
                    } else {
                        SOUND_SMOOTHING_ALPHA * rawDb + (1.0 - SOUND_SMOOTHING_ALPHA) * smoothedDb
                    }
                    if (resetPeakRequested.getAndSet(false)) {
                        maxDb = smoothedDb
                    }
                    if (smoothedDb > maxDb) maxDb = smoothedDb
                    val uiDb = smoothedDb
                    val uiPeak = maxDb
                    mainHandler.post {
                        if (!sessionRunning.get()) return@post
                        lastDb = uiDb
                        peakDb = uiPeak
                        hasSample = true
                        onSample(uiDb, uiPeak)
                    }
                }
            } catch (_: SecurityException) {
                failUnavailable(sessionRunning)
            } catch (_: IllegalStateException) {
                failUnavailable(sessionRunning)
            } finally {
                synchronized(recorderLock) {
                    if (activeRecorder === recorder) {
                        activeRecorder = null
                    }
                    try {
                        if (recorder?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            recorder.stop()
                        }
                    } catch (_: IllegalStateException) {
                        // Recorder may already be stopped by stop() or the audio HAL.
                    }
                    recorder?.release()
                }
            }
        }, "wdt-db-meter").apply {
            isDaemon = true
        }
        workerThread = worker
        worker.start()
    }

    fun resetPeak() {
        if (!isRunning) return
        resetPeakRequested.set(true)
        peakDb = lastDb
    }

    fun stop() {
        currentSession?.set(false)
        currentSession = null
        // Calling stop() on an active AudioRecord immediately unblocks a blocking read().
        synchronized(recorderLock) {
            val rec = activeRecorder
            if (rec != null && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                try {
                    rec.stop()
                } catch (_: IllegalStateException) {
                    // Recorder may already be stopped or released.
                }
            }
        }
    }

    private fun failUnavailable(sessionRunning: AtomicBoolean) {
        if (!sessionRunning.compareAndSet(true, false)) return
        mainHandler.post {
            if (currentSession === sessionRunning) {
                currentSession = null
            }
            onUnavailable()
        }
    }
}
