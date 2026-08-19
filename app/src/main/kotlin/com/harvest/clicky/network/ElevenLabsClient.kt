package com.harvest.clicky.network

import com.harvest.clicky.settings.AppSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private val JSON = "application/json".toMediaType()

/** Synthesizes speech via ElevenLabs TTS API. Direct port of ElevenLabsService.cs. */
class ElevenLabsClient(private val settings: AppSettings) {

    private val http = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Fetches MP3 bytes for [text]. Throws on failure. Run off the main thread. */
    fun fetchAudio(text: String): ByteArray {
        val voiceId = settings.elevenLabsVoiceId
        val url = settings.elevenLabsApiUrl(voiceId)

        val body = JSONObject().apply {
            put("text", text)
            put("model_id", "eleven_flash_v2_5")
            put("voice_settings", JSONObject().apply {
                put("stability", 0.5)
                put("similarity_boost", 0.75)
            })
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("xi-api-key", settings.elevenLabsApiKey)
            .addHeader("accept", "audio/mpeg")
            .post(body.toString().toRequestBody(JSON))
            .build()

        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw Exception("ElevenLabs error ${response.code}: ${response.body?.string()}")
            }
            return response.body!!.bytes()
        }
    }
}
