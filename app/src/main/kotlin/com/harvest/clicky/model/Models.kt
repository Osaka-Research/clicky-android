package com.harvest.clicky.model

enum class AppState { IDLE, LISTENING, PROCESSING, SPEAKING }

data class PointTarget(val x: Int, val y: Int, val label: String)

data class ScreenshotResult(val base64Jpeg: String, val width: Int, val height: Int, val label: String = "Screen")

/**
 * Caps history at [maxTurns] turns (role+text pairs). Mirrors ConversationHistory.cs —
 * only plain text is kept across turns; images are only ever sent for the current turn.
 */
class ConversationHistory(private val maxTurns: Int = 10) {
    data class Turn(val role: String, val content: String)

    private val turns = ArrayDeque<Turn>()
    val all: List<Turn> get() = turns.toList()

    fun addUserMessage(text: String) = add("user", text)
    fun addAssistantMessage(text: String) = add("assistant", text)

    private fun add(role: String, text: String) {
        if (text.isBlank()) return
        turns.addLast(Turn(role, text))
        while (turns.size > maxTurns) turns.removeFirst()
    }
}
