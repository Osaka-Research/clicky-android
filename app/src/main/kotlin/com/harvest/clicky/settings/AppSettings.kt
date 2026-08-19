package com.harvest.clicky.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Config store. Android has no editable settings.json next to the binary like the
 * Windows build — keys are entered once in MainActivity and kept in SharedPreferences.
 */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("clicky_settings", Context.MODE_PRIVATE)

    var anthropicApiKey: String
        get() = prefs.getString("anthropic_api_key", "") ?: ""
        set(v) = prefs.edit().putString("anthropic_api_key", v).apply()

    var elevenLabsApiKey: String
        get() = prefs.getString("elevenlabs_api_key", "") ?: ""
        set(v) = prefs.edit().putString("elevenlabs_api_key", v).apply()

    var elevenLabsVoiceId: String
        get() = prefs.getString("elevenlabs_voice_id", "21m00Tcm4TlvDq8ikWAM") ?: "21m00Tcm4TlvDq8ikWAM"
        set(v) = prefs.edit().putString("elevenlabs_voice_id", v).apply()

    var assemblyAiApiKey: String
        get() = prefs.getString("assemblyai_api_key", "") ?: ""
        set(v) = prefs.edit().putString("assemblyai_api_key", v).apply()

    var claudeModel: String
        get() = prefs.getString("claude_model", "claude-sonnet-4-6") ?: "claude-sonnet-4-6"
        set(v) = prefs.edit().putString("claude_model", v).apply()

    val claudeApiUrl: String get() = "https://api.anthropic.com/v1/messages"

    fun elevenLabsApiUrl(voiceId: String) = "https://api.elevenlabs.io/v1/text-to-speech/$voiceId"

    fun isComplete(): Boolean =
        anthropicApiKey.isNotBlank() && elevenLabsApiKey.isNotBlank() &&
            elevenLabsVoiceId.isNotBlank() && assemblyAiApiKey.isNotBlank()
}
