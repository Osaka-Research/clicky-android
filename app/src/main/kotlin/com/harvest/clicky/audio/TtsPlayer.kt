package com.harvest.clicky.audio

import android.media.MediaDataSource
import android.media.MediaPlayer
import kotlinx.coroutines.CompletableDeferred
import kotlin.math.min

/** Wraps an in-memory MP3 byte array so MediaPlayer can play it with no temp file. */
private class ByteArrayDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun close() {}
    override fun getSize(): Long = data.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val length = min(size.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, length)
        return length
    }
}

/** Plays ElevenLabs MP3 responses. Android equivalent of ElevenLabsService's NAudio playback. */
class TtsPlayer {

    private var player: MediaPlayer? = null
    private var pendingDone: CompletableDeferred<Unit>? = null

    /** Plays [mp3Bytes] and suspends until playback completes (or is stopped). */
    suspend fun play(mp3Bytes: ByteArray, onStarting: () -> Unit) {
        stop()

        val mp = MediaPlayer()
        player = mp
        mp.setDataSource(ByteArrayDataSource(mp3Bytes))

        val done = CompletableDeferred<Unit>()
        pendingDone = done
        mp.setOnCompletionListener { if (!done.isCompleted) done.complete(Unit) }
        mp.setOnErrorListener { _, _, _ -> if (!done.isCompleted) done.complete(Unit); true }

        mp.prepare()
        onStarting()
        mp.start()

        try {
            done.await()
        } finally {
            if (player === mp) {
                try { mp.release() } catch (_: Exception) {}
                player = null
            }
            if (pendingDone === done) pendingDone = null
        }
    }

    fun stop() {
        pendingDone?.let { if (!it.isCompleted) it.complete(Unit) }
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
    }

    val isPlaying: Boolean get() = player?.isPlaying == true
}
