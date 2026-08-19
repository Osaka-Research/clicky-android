package com.harvest.clicky.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.min

/**
 * PCM16 16kHz mono mic capture — the Android equivalent of AudioCaptureService.cs's
 * WASAPI loop. Streams ~100ms chunks to [onChunk] on a dedicated capture thread.
 */
class MicCapture {

    companion object {
        private const val TAG = "MicCapture"
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_MS = 100
    }

    var onChunk: ((ByteArray) -> Unit)? = null
    var onPowerLevel: ((Float) -> Unit)? = null

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    @Volatile private var running = false

    @SuppressLint("MissingPermission") // caller must have checked RECORD_AUDIO already
    fun start() {
        if (running) return

        val minBufSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val chunkBytes = SAMPLE_RATE * 2 /*bytes per sample*/ * CHUNK_MS / 1000
        val bufSize = maxOf(minBufSize, chunkBytes * 4)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord failed to initialize")
            record.release()
            return
        }

        audioRecord = record
        running = true
        record.startRecording()

        captureThread = thread(name = "mic-capture") {
            val buffer = ByteArray(chunkBytes)
            while (running) {
                val read = record.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val chunk = if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read)
                    onChunk?.invoke(chunk)
                    onPowerLevel?.invoke(rmsLevel(chunk))
                }
            }
        }
    }

    fun stop() {
        running = false
        captureThread?.join(500)
        captureThread = null
        audioRecord?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        audioRecord = null
    }

    private fun rmsLevel(pcm16: ByteArray): Float {
        var sum = 0.0
        var i = 0
        while (i + 1 < pcm16.size) {
            val sample = (pcm16[i].toInt() and 0xFF) or (pcm16[i + 1].toInt() shl 8)
            sum += abs(sample.toShort().toInt()).toDouble()
            i += 2
        }
        val samples = pcm16.size / 2
        if (samples == 0) return 0f
        val avg = sum / samples
        return min(1f, (avg / 3000.0).toFloat())
    }
}
