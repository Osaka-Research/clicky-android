package com.harvest.clicky.network

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Streams PCM16 audio to AssemblyAI's real-time transcription WebSocket API (v3).
 * Direct port of AssemblyAIService.cs — same URL, same "Turn" / "Begin" / "Termination"
 * message protocol, same force_end_utterance finalize control message.
 */
class AssemblyAiClient(private val apiKey: String) {

    companion object { private const val TAG = "AssemblyAiClient" }

    var onFinalTranscript: ((String) -> Unit)? = null
    var onInterimTranscript: ((String) -> Unit)? = null
    var onReceiveLoopEnded: (() -> Unit)? = null

    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket: no read timeout
        .build()

    private var ws: WebSocket? = null
    private var messagesReceived = 0

    fun connect(): CompletableDeferred<Unit> {
        val ready = CompletableDeferred<Unit>()
        val url = "wss://streaming.assemblyai.com/v3/ws?sample_rate=16000&encoding=pcm_s16le&speech_model=u3-rt-pro"
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", apiKey)
            .build()

        ws = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!ready.isCompleted) ready.complete(Unit)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                messagesReceived++
                Log.d(TAG, "Msg #$messagesReceived: $text")
                parseMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onReceiveLoopEnded?.invoke()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failure: ${t.message}")
                if (!ready.isCompleted) ready.completeExceptionally(t)
                onReceiveLoopEnded?.invoke()
            }
        })
        return ready
    }

    fun sendAudio(pcm16Chunk: ByteArray) {
        ws?.send(pcm16Chunk.toByteString(0, pcm16Chunk.size))
    }

    fun finalizeTurn() {
        ws?.send(JSONObject().put("force_end_utterance", true).toString())
    }

    private fun parseMessage(json: String) {
        try {
            val node = JSONObject(json)
            when (node.optString("type")) {
                "Begin" -> Log.d(TAG, "Session begun (id=${node.optString("id")})")
                "Turn" -> {
                    val transcript = node.optString("transcript", "")
                    val endOfTurn = node.optBoolean("end_of_turn", false)
                    if (endOfTurn) {
                        onFinalTranscript?.invoke(transcript)
                    } else if (transcript.isNotBlank()) {
                        onInterimTranscript?.invoke(transcript)
                    }
                }
                "Termination" -> Log.d(TAG, "Session terminated")
                else -> Log.d(TAG, "Unknown message type: ${node.optString("type", "(null)")}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Parse error: ${e.message} — raw: $json")
        }
    }

    fun close() {
        Log.d(TAG, "Disposing (msgs received: $messagesReceived)")
        ws?.close(1000, "done")
        ws = null
    }
}
