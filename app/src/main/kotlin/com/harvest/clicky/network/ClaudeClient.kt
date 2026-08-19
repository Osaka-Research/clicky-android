package com.harvest.clicky.network

import com.harvest.clicky.model.ConversationHistory
import com.harvest.clicky.model.PointTarget
import com.harvest.clicky.model.ScreenshotResult
import com.harvest.clicky.settings.AppSettings
import com.harvest.clicky.util.CoordinateHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

private val JSON = "application/json".toMediaType()

private val SYSTEM_PROMPT = """
    You are Clicky, a helpful AI assistant that can see the user's screen.
    You help users understand what they're looking at and answer questions about on-screen content.

    POINT tags — use ONLY when the user explicitly asks you to locate, show, find, or point to
    a specific element on screen (e.g. "where is the save button?", "point to the menu").
    Format as [POINT:x,y:label] where x,y are the screen coordinates in pixels of the element
    center, and label is a short description (2-4 words).

    CLICK tags — use ONLY when the user explicitly asks you to click, tap, press, or activate a
    specific element (e.g. "click the save button", "tap on settings", "open the menu for me").
    Format as [CLICK:x,y:label] with the same x,y,label meaning as POINT. A real tap is sent to
    that coordinate, so only use CLICK when the user clearly wants the action performed, not just
    shown — when in doubt, use POINT instead.

    Do NOT include POINT or CLICK tags for general questions, greetings, or answers that don't
    require locating or activating something on screen.

    Keep all responses concise and conversational — responses are spoken aloud via text-to-speech.
    Do not use markdown, bullet points, numbered lists, or code blocks.
    Speak naturally as if talking to someone sitting next to you, in the same language they used.
""".trimIndent()

private val POINT_TAG_REGEX = Regex("""\[POINT:(\d+),(\d+):([^\]]*)]""")
private val CLICK_TAG_REGEX = Regex("""\[CLICK:(\d+),(\d+):([^\]]*)]""")
private val ANY_TAG_REGEX = Regex("""\[(?:POINT|CLICK):\d+,\d+:[^\]]*]""")

class ClaudeClient(
    private val settings: AppSettings,
    private val history: ConversationHistory,
) {
    private val http = OkHttpClient.Builder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Streams text chunks as they arrive over SSE, then saves the turn to [history]. Collect on Dispatchers.IO. */
    fun streamResponse(transcript: String, screenshots: List<ScreenshotResult>): Flow<String> = flow {
        val content = JSONArray()
        for (shot in screenshots) {
            content.put(JSONObject().apply {
                put("type", "image")
                put("source", JSONObject().apply {
                    put("type", "base64")
                    put("media_type", "image/jpeg")
                    put("data", shot.base64Jpeg)
                })
            })
            content.put(JSONObject().apply {
                put("type", "text")
                put("text", shot.label)
            })
        }
        content.put(JSONObject().apply {
            put("type", "text")
            put("text", transcript)
        })

        val messages = JSONArray()
        for (turn in history.all) {
            messages.put(JSONObject().apply {
                put("role", turn.role)
                put("content", turn.content)
            })
        }
        messages.put(JSONObject().apply {
            put("role", "user")
            put("content", content)
        })

        val body = JSONObject().apply {
            put("model", settings.claudeModel)
            put("max_tokens", 1024)
            put("stream", true)
            put("system", SYSTEM_PROMPT)
            put("messages", messages)
        }

        val request = Request.Builder()
            .url(settings.claudeApiUrl)
            .addHeader("x-api-key", settings.anthropicApiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("accept", "text/event-stream")
            .post(body.toString().toRequestBody(JSON))
            .build()

        val fullResponse = StringBuilder()

        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw Exception("Claude API error ${response.code}: ${response.body?.string()}")
            }
            val reader = BufferedReader(InputStreamReader(response.body!!.byteStream()))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val l = line ?: continue
                if (!l.startsWith("data: ")) continue
                val data = l.substring("data: ".length)
                if (data == "[DONE]") break
                try {
                    val node = JSONObject(data)
                    if (node.optString("type") == "content_block_delta") {
                        val chunk = node.optJSONObject("delta")?.optString("text")
                        if (!chunk.isNullOrEmpty()) {
                            fullResponse.append(chunk)
                            emit(chunk)
                        }
                    }
                } catch (_: Exception) { /* skip malformed line */ }
            }
        }

        val responseText = fullResponse.toString()
        val cleanText = ANY_TAG_REGEX.replace(responseText, "").trim()
        history.addUserMessage(transcript)
        history.addAssistantMessage(cleanText)
    }

    fun parsePoints(responseText: String): List<PointTarget> = parseTagged(responseText, POINT_TAG_REGEX)

    fun parseClicks(responseText: String): List<PointTarget> = parseTagged(responseText, CLICK_TAG_REGEX)

    private fun parseTagged(responseText: String, regex: Regex): List<PointTarget> =
        regex.findAll(responseText).mapNotNull { m ->
            val x = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val y = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            PointTarget(x, y, m.groupValues[3])
        }.toList()

    /** Strips [POINT:...] and [CLICK:...] tags before sending text to TTS. */
    fun stripPointTags(text: String): String = ANY_TAG_REGEX.replace(text, "").trim()

    /**
     * Uses Claude's Computer Use API to precisely locate a named UI element on screen.
     * Returns null if the element can't be found.
     */
    fun detectElement(
        base64Jpeg: String,
        elementDescription: String,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int>? {
        val (cuW, cuH) = CoordinateHelper.detectComputerUseResolution(screenWidth, screenHeight)

        val body = JSONObject().apply {
            put("model", settings.claudeModel)
            put("max_tokens", 256)
            put("tools", JSONArray().put(JSONObject().apply {
                put("type", "computer_20251124")
                put("name", "computer")
                put("display_width_px", cuW)
                put("display_height_px", cuH)
            }))
            put("messages", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("content", JSONArray().apply {
                    put(JSONObject().apply {
                        put("type", "image")
                        put("source", JSONObject().apply {
                            put("type", "base64")
                            put("media_type", "image/jpeg")
                            put("data", base64Jpeg)
                        })
                    })
                    put(JSONObject().apply {
                        put("type", "text")
                        put("text", "Locate the '$elementDescription' element on this screen and move the mouse to it.")
                    })
                })
            }))
        }

        val request = Request.Builder()
            .url(settings.claudeApiUrl)
            .addHeader("x-api-key", settings.anthropicApiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("anthropic-beta", "computer-use-2025-11-24")
            .post(body.toString().toRequestBody(JSON))
            .build()

        http.newCall(request).execute().use { response ->
            val json = response.body?.string() ?: return null
            if (!response.isSuccessful) throw Exception("Computer Use API error ${response.code}: $json")

            val node = JSONObject(json)
            val content = node.optJSONArray("content") ?: return null
            for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                if (block.optString("type") == "tool_use" && block.optString("name") == "computer") {
                    val coord = block.optJSONObject("input")?.optJSONArray("coordinate") ?: continue
                    if (coord.length() >= 2) {
                        val cuX = coord.getInt(0)
                        val cuY = coord.getInt(1)
                        val physX = (cuX.toDouble() / cuW * screenWidth).toInt()
                        val physY = (cuY.toDouble() / cuH * screenHeight).toInt()
                        return physX to physY
                    }
                }
            }
        }
        return null
    }
}
